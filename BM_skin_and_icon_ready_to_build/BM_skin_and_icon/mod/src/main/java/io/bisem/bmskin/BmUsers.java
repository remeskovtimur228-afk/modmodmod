package io.bisem.bmskin;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerSkin;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Client-side cache: who is a Bisem Launcher user and which synced skin texture they have. */
public final class BmUsers {
    /** @param texture null until the skin PNG has been downloaded and uploaded to the GPU */
    record Entry(String sha, boolean slim, Identifier texture) {}

    private static final Map<UUID, Entry> USERS = new ConcurrentHashMap<>();

    private BmUsers() {}

    public static boolean isBm(UUID id) {
        return id != null && USERS.containsKey(id);
    }

    static void markUser(UUID id, String sha, boolean slim) {
        Entry old = USERS.get(id);
        if (old != null && old.sha().equals(sha)) return;
        USERS.put(id, new Entry(sha, slim, null));
    }

    static void retainOnly(java.util.Set<UUID> online) {
        USERS.keySet().retainAll(online);
    }

    static boolean needsSkin(UUID id) {
        Entry e = USERS.get(id);
        return e != null && e.sha() != null && !e.sha().isEmpty() && e.texture() == null;
    }

    static String shaOf(UUID id) {
        Entry e = USERS.get(id);
        return e == null ? null : e.sha();
    }

    /** Must run on the render thread. */
    static void setSkin(UUID id, byte[] png) {
        Entry e = USERS.get(id);
        if (e == null) return;
        try {
            NativeImage img = NativeImage.read(new java.io.ByteArrayInputStream(png));
            Identifier tex = Identifier.fromNamespaceAndPath("bm_skin_and_icon", "skin/" + id);
            Minecraft.getInstance().getTextureManager()
                    .register(tex, new DynamicTexture(() -> "bm_skin_" + id, img));
            USERS.put(id, new Entry(e.sha(), e.slim(), tex));
        } catch (Exception ex) {
            BmSkinAndIcon.LOG.warn("bad skin for {}: {}", id, ex.toString());
        }
    }

    /** @return a new PlayerSkin using the synced texture, or null to keep the original. */
    public static PlayerSkin applySkin(UUID id, PlayerSkin orig) {
        Entry e = USERS.get(id);
        if (e == null || e.texture() == null) return null;
        // NOTE: PlayerSkin's constructor / model enum changed between Minecraft versions.
        // If this line does not compile on your version, adjust it to the current PlayerSkin record.
        return new PlayerSkin(e.texture(), orig.textureUrl(), orig.capeTexture(), orig.elytraTexture(),
                e.slim() ? PlayerSkin.Model.SLIM : PlayerSkin.Model.WIDE, orig.secure());
    }
}
