package com.electro.hycitizens.interactions;

import com.electro.hycitizens.HyCitizensPlugin;
import com.electro.hycitizens.components.CitizenNpcIdentityComponent;
import com.electro.hycitizens.models.CitizenData;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.npc.components.NPCComponent;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.protocol.Packet;
import com.hypixel.hytale.protocol.packets.interaction.SyncInteractionChain;
import com.hypixel.hytale.protocol.packets.interaction.SyncInteractionChains;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.UUIDComponent;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.io.PacketHandler;
import com.hypixel.hytale.server.core.io.adapter.PacketAdapters;
import com.hypixel.hytale.server.core.io.adapter.PacketWatcher;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

import javax.annotation.Nonnull;
import java.awt.*;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static com.hypixel.hytale.logger.HytaleLogger.getLogger;

public class PlayerInteractionHandler implements PacketWatcher {
    private final ConcurrentHashMap<UUID, Long> interactionCooldowns;
    private static final long COOLDOWN_MS = 500;

    public PlayerInteractionHandler() {
        this.interactionCooldowns = new ConcurrentHashMap<>();
    }

    public void register() {
        PacketAdapters.registerInbound(this);
    }

    public void unregister() {
        try {
            PacketAdapters.class.getMethod("unregisterInbound", PacketWatcher.class).invoke(null, this);
        } catch (NoSuchMethodException ignored) {
            // Older API versions may not expose explicit unregistration.
        } catch (Exception e) {
            getLogger().atWarning().withCause(e).log("Failed to unregister interaction packet watcher.");
        }
    }

    @Override
    public void accept(PacketHandler packetHandler, Packet packet) {
        if (!(packet instanceof SyncInteractionChains interactionChains)) {
            return;
        }

        try {
            SyncInteractionChain[] updates = interactionChains.updates;

            if (packetHandler.getAuth() == null)
                return;

            // Get player from packet handler
            UUID playerUuid = packetHandler.getAuth().getUuid();
            PlayerRef playerRef = Universe.get().getPlayer(playerUuid);

            if (playerRef == null || !playerRef.isValid()) {
                return;
            }

            World world = Universe.get().getWorld(playerRef.getWorldUuid());

            if (world == null) {
                return;
            }

            // Process each interaction
            world.execute(() -> {
                for (SyncInteractionChain chain : updates) {
                    handleInteraction(playerRef, chain);
                }
            });
        } catch (Exception e) {
            getLogger().atWarning().withCause(e).log("Error handling player interaction");
        }
    }

    private void handleInteraction(@Nonnull PlayerRef playerRef, @Nonnull SyncInteractionChain chain) {
        InteractionType type = chain.interactionType;
        if (type != InteractionType.Use && type != InteractionType.Secondary && type != InteractionType.Primary) {
            return;
        }

        if (chain.data == null) {
            return;
        }

        if (!checkCooldown(playerRef.getUuid())) {
            return;
        }

        String interactionSource = (type == InteractionType.Use)
                ? CitizenInteraction.SOURCE_F_KEY
                : CitizenInteraction.SOURCE_LEFT_CLICK;

        Ref<EntityStore> playerEntityRef = playerRef.getReference();
        if (playerEntityRef == null || !playerEntityRef.isValid()) {
            return;
        }

        Store<EntityStore> store = playerEntityRef.getStore();
        Ref<EntityStore> entity = store.getExternalData().getRefFromNetworkId(chain.data.entityId);
        if (entity == null) {
            return;
        }

        UUID interactedUuid = null;
        UUIDComponent uuidComponent = entity.getStore().getComponent(entity, UUIDComponent.getComponentType());
        if (uuidComponent != null) {
            interactedUuid = uuidComponent.getUuid();
        }

        CitizenNpcIdentityComponent identityComponent =
                entity.getStore().getComponent(entity, CitizenNpcIdentityComponent.getComponentType());
        String identityCitizenId = (identityComponent != null) ? identityComponent.getCitizenId() : null;

        NPCComponent npc = entity.getStore().getComponent(entity, NPCComponent.getComponentType());
        String roleName = null;
        if (npc != null) {
            roleName = npc.getRole() != null ? npc.getRole().getRoleName() : npc.getRoleName();
        }

        CitizenData citizen = null;
        if (identityCitizenId != null) {
            citizen = HyCitizensPlugin.get().getCitizensManager().getCitizen(identityCitizenId);
        }
        if (citizen == null && roleName != null && roleName.startsWith("HyCitizens_")) {
            int secondUnderscore = roleName.indexOf('_', 11);
            if (secondUnderscore > 11) {
                String idCandidate = roleName.substring(11, secondUnderscore);
                citizen = HyCitizensPlugin.get().getCitizensManager().getCitizen(idCandidate);
            }
        }

        if (citizen == null) {
            List<CitizenData> citizens = HyCitizensPlugin.get().getCitizensManager().getAllCitizens();
            for (CitizenData candidate : citizens) {
                Ref<EntityStore> npcRef = candidate.getNpcRef();
                boolean isDirectRefMatch = npcRef != null && npcRef.isValid() && npcRef.equals(entity);
                boolean isUuidMatch = interactedUuid != null && candidate.getSpawnedUUID() != null
                        && candidate.getSpawnedUUID().equals(interactedUuid);

                if (isDirectRefMatch || isUuidMatch) {
                    citizen = candidate;
                    break;
                }
            }
        }

        if (citizen == null) {
            return;
        }

        final CitizenData matchedCitizen = citizen;
        Ref<EntityStore> npcRef = matchedCitizen.getNpcRef();
        boolean isDirectRefMatch = npcRef != null && npcRef.isValid() && npcRef.equals(entity);

        World entityWorld = store.getExternalData() != null ? store.getExternalData().getWorld() : null;
        UUID entityWorldUuid = (entityWorld != null && entityWorld.getWorldConfig() != null)
                ? entityWorld.getWorldConfig().getUuid()
                : null;
        boolean isPrimaryWorld = entityWorldUuid != null && entityWorldUuid.equals(matchedCitizen.getWorldUUID());

        if (isPrimaryWorld && !isDirectRefMatch) {
            HyCitizensPlugin.get().getCitizensManager().bindCitizenEntityRef(matchedCitizen, entity);
            if (entityWorld != null) {
                entityWorld.execute(() -> HyCitizensPlugin.get().getCitizensManager().restoreResolvedCitizenState(matchedCitizen, entity, false));
            }
        } else if (!isPrimaryWorld) {
            HyCitizensPlugin.get().getCitizensManager().applyCitizenComponentsToEntity(store, entity, matchedCitizen);
        }

        if (type != InteractionType.Use
                && HyCitizensPlugin.get().getCitizensUI().tryCompleteFollowTargetSelection(playerRef, matchedCitizen)) {
            return;
        }

        if (!handleCitizenStick(playerRef, matchedCitizen)) {
            CitizenInteraction.handleInteraction(matchedCitizen, playerRef, interactionSource);
        }
    }

    private boolean handleCitizenStick(@Nonnull PlayerRef playerRef, CitizenData citizen) {
        Ref<EntityStore> ref = playerRef.getReference();
        if (ref == null || !ref.isValid()) {
            return false;
        }

        Player player = ref.getStore().getComponent(ref, Player.getComponentType());
        if (player == null) {
            return false;
        }

        ItemStack held = InventoryComponent.getItemInHand(ref.getStore(), ref);
        if (held == null || !"CitizenStick".equals(held.getItemId())) {
            return false;
        }

        if (!playerRef.hasPermission("hycitizens.admin")) {
            playerRef.sendMessage(Message.raw("You need hycitizens.admin to use the Citizen Stick.").color(Color.RED));
            return false;
        }

        HyCitizensPlugin.get().getCitizensUI().openEditCitizenGUI(playerRef, ref.getStore(), citizen);

        return true;
    }

    private boolean checkCooldown(@Nonnull UUID playerUuid) {
        long currentTime = System.currentTimeMillis();
        Long lastInteraction = interactionCooldowns.get(playerUuid);

        if (lastInteraction != null && (currentTime - lastInteraction) < COOLDOWN_MS) {
            return false; // Still on cooldown
        }

        // Update cooldown timestamp
        interactionCooldowns.put(playerUuid, currentTime);
        return true;
    }

    public void clearCooldown(@Nonnull UUID playerUuid) {
        interactionCooldowns.remove(playerUuid);
    }
}
