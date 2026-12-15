package io.bisem.bmskin;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * BM skin and icon.
 *  - registers this player on the sync server (proving account ownership through Mojang's session server),
 *  - uploads the skin that Bisem Launcher put into resourcepacks/BisemSkin.zip,
 *  - every ~20 s asks the server which players from the Tab list are Bisem users and fetches their skins.
 */
public final class BmSkinAndIcon implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("BM skin and icon");
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    private static final int QUERY_EVERY_TICKS = 400;   // 20 s
    private static final int PING_EVERY_TICKS = 6000;   // 5 min

    private static String server = "";
    private static boolean enabled = true;
    private static volatile String token;
    private static int tick;
    private static boolean started;

    @Override
    public void onInitializeClient() {
        loadConfig();
        if (!enabled || server.isEmpty()) {
            LOG.warn("No server set in config/bm_skin_and_icon.properties - the icon and skin sync stay off.");
            return;
        }
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (mc.player == null || mc.getConnection() == null) { started = false; return; }
            if (!started) { started = true; tick = 0; register(mc); }
            tick++;
            if (tick % QUERY_EVERY_TICKS == 1) query(mc);
            if (tick % PING_EVERY_TICKS == 0) ping();
        });
    }

    private static void loadConfig() {
        Path cfg = FabricLoader.getInstance().getConfigDir().resolve("bm_skin_and_icon.properties");
        Properties p = new Properties();
        try {
            if (Files.exists(cfg)) try (var in = Files.newInputStream(cfg)) { p.load(in); }
            else {
                p.setProperty("enabled", "true");
                p.setProperty("server", "");
                try (var out = Files.newOutputStream(cfg)) {
                    p.store(out, "BM skin and icon. server = URL of your sync server, e.g. https://bm.example.com");
                }
            }
        } catch (IOException e) { LOG.warn("config: {}", e.toString()); }
        enabled = Boolean.parseBoolean(p.getProperty("enabled", "true"));
        server = p.getProperty("server", "").trim().replaceAll("/+$", "");
    }

    // ---- skin from Bisem Launcher -------------------------------------------------------
    private static record LocalSkin(byte[] png, boolean slim) {}

    private static LocalSkin readLauncherSkin() {
        Path zip = FabricLoader.getInstance().getGameDir().resolve("resourcepacks").resolve("BisemSkin.zip");
        if (!Files.exists(zip)) return null;
        try (ZipFile z = new ZipFile(zip.toFile())) {
            for (boolean slim : new boolean[]{false, true}) {
                String dir = "assets/minecraft/textures/entity/player/" + (slim ? "slim/" : "wide/");
                for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
                    ZipEntry e = en.nextElement();
                    if (e.getName().startsWith(dir) && e.getName().endsWith(".png")) {
                        try (var in = z.getInputStream(e)) { return new LocalSkin(in.readAllBytes(), slim); }
                    }
                }
            }
        } catch (IOException e) { LOG.warn("cannot read BisemSkin.zip: {}", e.toString()); }
        return null;
    }

    // ---- network ------------------------------------------------------------------------
    private static void register(Minecraft mc) {
        UUID id = mc.getUser().getProfileId();
        String name = mc.getUser().getName();
        HTTP.sendAsync(req("/v1/challenge").GET().build(), HttpResponse.BodyHandlers.ofString()).thenAccept(r -> {
            try {
                String challenge = JsonParser.parseString(r.body()).getAsJsonObject().get("challenge").getAsString();
                // Standard Mojang handshake: proves to the server that we own this account without sending the token.
                // NOTE: access path to the session service differs between Minecraft versions; adjust if needed.
                try {
                    mc.services().sessionService().joinServer(id, mc.getUser().getAccessToken(), challenge);
                } catch (Exception authErr) {
                    LOG.info("joinServer failed (offline account?): {}", authErr.toString());
                }
                JsonObject body = new JsonObject();
                body.addProperty("uuid", id.toString());
                body.addProperty("name", name);
                body.addProperty("challenge", challenge);
                LocalSkin skin = readLauncherSkin();
                if (skin != null) {
                    body.addProperty("skin", Base64.getEncoder().encodeToString(skin.png()));
                    body.addProperty("slim", skin.slim());
                }
                HTTP.sendAsync(req("/v1/register").header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
                        HttpResponse.BodyHandlers.ofString()).thenAccept(rr -> {
                    if (rr.statusCode() == 200) {
                        token = JsonParser.parseString(rr.body()).getAsJsonObject().get("token").getAsString();
                        LOG.info("registered on sync server");
                    } else LOG.warn("register failed: HTTP {} {}", rr.statusCode(), rr.body());
                });
            } catch (Exception e) { LOG.warn("register: {}", e.toString()); }
        }).exceptionally(e -> { LOG.warn("register: {}", e.toString()); return null; });
    }

    private static void ping() {
        String t = token;
        if (t == null) return;
        JsonObject b = new JsonObject(); b.addProperty("token", t);
        HTTP.sendAsync(req("/v1/ping").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(b.toString())).build(), HttpResponse.BodyHandlers.discarding());
    }

    private static void query(Minecraft mc) {
        var conn = mc.getConnection();
        if (conn == null) return;
        Set<UUID> online = new HashSet<>();
        for (PlayerInfo pi : conn.getOnlinePlayers()) online.add(pi.getProfile().id());
        BmUsers.retainOnly(online);
        JsonArray arr = new JsonArray();
        online.forEach(u -> arr.add(u.toString()));
        JsonObject b = new JsonObject(); b.add("uuids", arr);
        HTTP.sendAsync(req("/v1/query").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(b.toString())).build(), HttpResponse.BodyHandlers.ofString())
            .thenAccept(r -> {
                if (r.statusCode() != 200) return;
                JsonObject users = JsonParser.parseString(r.body()).getAsJsonObject().getAsJsonObject("users");
                for (var en : users.entrySet()) {
                    UUID u = UUID.fromString(en.getKey());
                    JsonObject o = en.getValue().getAsJsonObject();
                    String sha = o.has("skin") && !o.get("skin").isJsonNull() ? o.get("skin").getAsString() : "";
                    BmUsers.markUser(u, sha, o.has("slim") && o.get("slim").getAsBoolean());
                    if (BmUsers.needsSkin(u)) downloadSkin(mc, u, sha);
                }
            }).exceptionally(e -> null);
    }

    private static void downloadSkin(Minecraft mc, UUID u, String sha) {
        HTTP.sendAsync(req("/v1/skin/" + sha + ".png").GET().build(), HttpResponse.BodyHandlers.ofByteArray())
            .thenAccept(r -> {
                if (r.statusCode() == 200 && sha.equals(BmUsers.shaOf(u))) mc.execute(() -> BmUsers.setSkin(u, r.body()));
            });
    }

    private static HttpRequest.Builder req(String path) {
        return HttpRequest.newBuilder(URI.create(server + path)).timeout(Duration.ofSeconds(10))
                .header("User-Agent", "BM-skin-and-icon/1.0");
    }
}
