package com.eduproxx.snowgolemguard;

import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.*;

public class SnowGolemGuard extends JavaPlugin implements Listener {

    private NamespacedKey ownerKey, ownerNameKey, radiusKey, damageKey, maxHealthKey, followKey, blacklistKey, blockItemKey;
    private NamespacedKey turretModeKey, fireResistKey, fireAspectKey, soulSlowKey;

    private final Map<Location, UUID> blockToGolem = new HashMap<>();
    private final Map<UUID, Location> golemToBlock = new HashMap<>();
    private final Map<Location, UUID> blockToLabel = new HashMap<>();
    private final Map<UUID, Location> editingBlacklist = new HashMap<>();
    private final Map<UUID, Location> openMenuBlock = new HashMap<>();
    private final Map<UUID, UUID> forcedTarget = new HashMap<>();
    private final Map<UUID, Integer> shootCooldown = new HashMap<>();
    private final Map<Location, RespawnData> pendingRespawns = new HashMap<>();

    private record RespawnData(String ownerId, String ownerName, int radius, double damage, double maxHealth,
                               byte follow, String blacklist, byte turretMode, byte fireResist,
                               byte fireAspect, byte soulSlow, int secondsLeft) {}

    @Override
    public void onEnable() {
        ownerKey = new NamespacedKey(this, "snow_owner");
        ownerNameKey = new NamespacedKey(this, "snow_owner_name");
        radiusKey = new NamespacedKey(this, "snow_radius");
        damageKey = new NamespacedKey(this, "snow_damage");
        maxHealthKey = new NamespacedKey(this, "snow_max_health");
        followKey = new NamespacedKey(this, "snow_follow");
        blacklistKey = new NamespacedKey(this, "snow_blacklist");
        blockItemKey = new NamespacedKey(this, "snow_block_item");
        turretModeKey = new NamespacedKey(this, "snow_turret_mode");
        fireResistKey = new NamespacedKey(this, "snow_fire_resist");
        fireAspectKey = new NamespacedKey(this, "snow_fire_aspect");
        soulSlowKey = new NamespacedKey(this, "snow_soul_slow");

        getServer().getPluginManager().registerEvents(this, this);

        // Bucle rápido (cada 10 ticks = 0.5s) para disparo de torreta y modo vigilante
        new BukkitRunnable() {
            int secondCounter = 0;
            @Override
            public void run() {
                tickShoot();
                secondCounter++;
                if (secondCounter >= 2) {
                    secondCounter = 0;
                    tickGolems();
                    tickRespawns();
                }
            }
        }.runTaskTimer(this, 10L, 10L);

        getLogger().info("SnowGolemGuard 2.0 activado correctamente.");
    }

    @EventHandler
    public void onGolemSpawn(EntitySpawnEvent event) {
        if (!(event.getEntity() instanceof Snowman golem)) return;
        if (golem.getPersistentDataContainer().has(ownerKey, PersistentDataType.STRING)) return;

        Player nearest = golem.getWorld().getPlayers().stream()
                .filter(p -> p.getLocation().distanceSquared(golem.getLocation()) <= 64)
                .min(Comparator.comparingDouble(p -> p.getLocation().distanceSquared(golem.getLocation())))
                .orElse(null);

        if (nearest == null) return;

        initGolemData(golem, nearest.getUniqueId().toString(), nearest.getName(),
                24, 2.0, 20.0, (byte) 0, "", (byte) 1, (byte) 0, (byte) 0, (byte) 0);
        Block base = golem.getLocation().getBlock().getRelative(0, -1, 0);
        base.setType(Material.PACKED_ICE);
        linkGolemToBlock(golem, base.getLocation(), nearest.getName());

        nearest.sendMessage(ChatColor.AQUA + "[SnowGolemGuard] ¡Torreta vinculada a " + nearest.getName() + "! Clic derecho en el hielo compacto para configurar.");
    }

    private void initGolemData(Snowman golem, String ownerId, String ownerName, int radius, double damage,
                               double maxHealth, byte follow, String blacklist, byte turretMode,
                               byte fireResist, byte fireAspect, byte soulSlow) {
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        pdc.set(ownerKey, PersistentDataType.STRING, ownerId);
        pdc.set(ownerNameKey, PersistentDataType.STRING, ownerName);
        pdc.set(radiusKey, PersistentDataType.INTEGER, radius);
        pdc.set(damageKey, PersistentDataType.DOUBLE, damage);
        pdc.set(maxHealthKey, PersistentDataType.DOUBLE, maxHealth);
        pdc.set(followKey, PersistentDataType.BYTE, follow);
        pdc.set(blacklistKey, PersistentDataType.STRING, blacklist);
        pdc.set(turretModeKey, PersistentDataType.BYTE, turretMode);
        pdc.set(fireResistKey, PersistentDataType.BYTE, fireResist);
        pdc.set(fireAspectKey, PersistentDataType.BYTE, fireAspect);
        pdc.set(soulSlowKey, PersistentDataType.BYTE, soulSlow);

        AttributeInstance attr = golem.getAttribute(Attribute.MAX_HEALTH);
        if (attr != null) {
            attr.setBaseValue(maxHealth);
            golem.setHealth(Math.min(maxHealth, attr.getValue()));
        }
        golem.setAI(turretMode == 0);
    }

    private void linkGolemToBlock(Snowman golem, Location blockLoc, String ownerName) {
        blockToGolem.put(blockLoc, golem.getUniqueId());
        golemToBlock.put(golem.getUniqueId(), blockLoc);
        spawnBlockLabel(blockLoc, ChatColor.AQUA + "Torreta de " + ChatColor.WHITE + ownerName);
    }

    private void spawnBlockLabel(Location blockLoc, String text) {
        removeBlockLabel(blockLoc);
        Location labelLoc = blockLoc.clone().add(0.5, 1.35, 0.5);
        TextDisplay display = (TextDisplay) blockLoc.getWorld().spawnEntity(labelLoc, EntityType.TEXT_DISPLAY);
        display.setText(text);
        display.setBillboard(Display.Billboard.CENTER);
        display.setSeeThrough(false);
        blockToLabel.put(blockLoc, display.getUniqueId());
    }

    private void removeBlockLabel(Location blockLoc) {
        UUID labelId = blockToLabel.remove(blockLoc);
        if (labelId != null) {
            Entity e = Bukkit.getEntity(labelId);
            if (e != null) e.remove();
        }
    }

    // Inmunidad al fuego / lava / biomas cálidos si tiene la mejora
    @EventHandler
    public void onFireDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Snowman golem)) return;
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        if (pdc.getOrDefault(fireResistKey, PersistentDataType.BYTE, (byte) 0) == 1) {
            EntityDamageEvent.DamageCause cause = event.getCause();
            if (cause == EntityDamageEvent.DamageCause.FIRE || cause == EntityDamageEvent.DamageCause.FIRE_TICK
                    || cause == EntityDamageEvent.DamageCause.LAVA || cause == EntityDamageEvent.DamageCause.MELTING
                    || cause == EntityDamageEvent.DamageCause.HOT_FLOOR) {
                event.setCancelled(true);
                golem.setFireTicks(0);
            }
        }
    }

    // Impacto de bolas de nieve con daño, fuego y lentitud mejorada
    @EventHandler
    public void onSnowballHit(ProjectileHitEvent event) {
        if (!(event.getEntity() instanceof Snowball snowball)) return;
        if (!(snowball.getShooter() instanceof Snowman golem)) return;
        if (!(event.getHitEntity() instanceof LivingEntity target)) return;

        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        String ownerStr = pdc.get(ownerKey, PersistentDataType.STRING);
        if (ownerStr == null) return;

        if (target instanceof Player p && p.getUniqueId().toString().equals(ownerStr)) {
            event.setCancelled(true);
            return;
        }

        double dmg = pdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 2.0);
        target.damage(dmg, golem);

        boolean hasSoulSlow = pdc.getOrDefault(soulSlowKey, PersistentDataType.BYTE, (byte) 0) == 1;
        if (hasSoulSlow) {
            target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 60, 1)); // Lentitud II x 3s
        } else {
            target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 40, 0)); // Lentitud I x 2s
        }

        boolean hasFireAspect = pdc.getOrDefault(fireAspectKey, PersistentDataType.BYTE, (byte) 0) == 1;
        if (hasFireAspect) {
            target.setFireTicks(60); // Quema por 3s
        }
    }

    // Respawn en 30 segundos
    @EventHandler
    public void onGolemDeath(EntityDeathEvent event) {
        if (!(event.getEntity() instanceof Snowman golem)) return;
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        String ownerId = pdc.get(ownerKey, PersistentDataType.STRING);
        if (ownerId == null) return;

        Location blockLoc = golemToBlock.remove(golem.getUniqueId());
        forcedTarget.remove(golem.getUniqueId());
        shootCooldown.remove(golem.getUniqueId());
        if (blockLoc == null) return;

        blockToGolem.remove(blockLoc);
        String ownerName = pdc.getOrDefault(ownerNameKey, PersistentDataType.STRING, "Desconocido");
        RespawnData data = new RespawnData(
                ownerId, ownerName,
                pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24),
                pdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 2.0),
                pdc.getOrDefault(maxHealthKey, PersistentDataType.DOUBLE, 20.0),
                pdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0),
                pdc.getOrDefault(blacklistKey, PersistentDataType.STRING, ""),
                pdc.getOrDefault(turretModeKey, PersistentDataType.BYTE, (byte) 1),
                pdc.getOrDefault(fireResistKey, PersistentDataType.BYTE, (byte) 0),
                pdc.getOrDefault(fireAspectKey, PersistentDataType.BYTE, (byte) 0),
                pdc.getOrDefault(soulSlowKey, PersistentDataType.BYTE, (byte) 0),
                30
        );
        pendingRespawns.put(blockLoc, data);
        spawnBlockLabel(blockLoc, ChatColor.AQUA + "Reapareciendo en 30s...");
    }

    private void tickRespawns() {
        if (pendingRespawns.isEmpty()) return;
        for (Location loc : new ArrayList<>(pendingRespawns.keySet())) {
            RespawnData d = pendingRespawns.get(loc);
            if (d == null) continue;
            int next = d.secondsLeft() - 1;

            if (next <= 0) {
                pendingRespawns.remove(loc);
                if (loc.getBlock().getType() == Material.PACKED_ICE) {
                    Snowman golem = (Snowman) loc.getWorld().spawnEntity(loc.clone().add(0.5, 1.0, 0.5), EntityType.SNOW_GOLEM);
                    initGolemData(golem, d.ownerId(), d.ownerName(), d.radius(), d.damage(), d.maxHealth(),
                            d.follow(), d.blacklist(), d.turretMode(), d.fireResist(), d.fireAspect(), d.soulSlow());
                    linkGolemToBlock(golem, loc, d.ownerName());
                } else {
                    removeBlockLabel(loc);
                }
            } else {
                pendingRespawns.put(loc, new RespawnData(d.ownerId(), d.ownerName(), d.radius(), d.damage(), d.maxHealth(),
                        d.follow(), d.blacklist(), d.turretMode(), d.fireResist(), d.fireAspect(), d.soulSlow(), next));
                UUID labelId = blockToLabel.get(loc);
                if (labelId != null && Bukkit.getEntity(labelId) instanceof TextDisplay td) {
                    td.setText(ChatColor.AQUA + "Reapareciendo en " + next + "s...");
                }
            }
        }
    }

    // Disparo rápido en modo torreta (0.5s) y lento en modo vigilante (2.0s)
    private void tickShoot() {
        for (World world : Bukkit.getWorlds()) {
            for (Snowman golem : world.getEntitiesByClass(Snowman.class)) {
                PersistentDataContainer pdc = golem.getPersistentDataContainer();
                String ownerStr = pdc.get(ownerKey, PersistentDataType.STRING);
                if (ownerStr == null) continue;

                boolean turret = pdc.getOrDefault(turretModeKey, PersistentDataType.BYTE, (byte) 1) == 1;
                int radius = pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24);

                // En modo torreta lo mantiene clavado al centro del bloque de hielo
                if (turret) {
                    Location base = golemToBlock.get(golem.getUniqueId());
                    if (base != null) {
                        Location center = base.clone().add(0.5, 1.0, 0.5);
                        if (golem.getLocation().distanceSquared(center) > 0.25) {
                            golem.teleport(center);
                        }
                    }
                }

                // 1. Revisa si ya tiene un objetivo forzado válido (PvP o Blacklist)
                LivingEntity target = null;
                UUID fId = forcedTarget.get(golem.getUniqueId());
                if (fId != null) {
                    Entity e = Bukkit.getEntity(fId);
                    if (e instanceof LivingEntity le && !le.isDead()
                            && le.getWorld().equals(world)
                            && le.getLocation().distanceSquared(golem.getLocation()) <= radius * radius) {
                        if (!(le instanceof Player p) || (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE)) {
                            target = le;
                        }
                    } else {
                        forcedTarget.remove(golem.getUniqueId());
                    }
                }

                // 2. Si no tiene objetivo forzado, busca Blacklist o mobs hostiles cercanos
                if (target == null) {
                    String blStr = pdc.getOrDefault(blacklistKey, PersistentDataType.STRING, "");
                    Set<String> bl = new HashSet<>();
                    if (!blStr.isEmpty()) {
                        for (String name : blStr.split(",")) {
                            if (!name.trim().isEmpty()) bl.add(name.trim().toLowerCase());
                        }
                    }

                    double bestDistSq = radius * radius;
                    for (Entity e : golem.getNearbyEntities(radius, radius, radius)) {
                        if (!(e instanceof LivingEntity le) || le.isDead() || e.equals(golem)) continue;
                        if (le instanceof Player p) {
                            if (p.getUniqueId().toString().equals(ownerStr)) continue;
                            if ((p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE)
                                    && bl.contains(p.getName().toLowerCase())) {
                                double dSq = le.getLocation().distanceSquared(golem.getLocation());
                                if (dSq < bestDistSq) {
                                    bestDistSq = dSq;
                                    target = le;
                                }
                            }
                        } else if (le instanceof Monster) {
                            double dSq = le.getLocation().distanceSquared(golem.getLocation());
                            if (dSq < bestDistSq) {
                                bestDistSq = dSq;
                                target = le;
                            }
                        }
                    }
                    if (target != null) {
                        forcedTarget.put(golem.getUniqueId(), target.getUniqueId());
                    }
                }

                if (target == null) continue;

                // Control de cadencia de disparo
                int cd = shootCooldown.getOrDefault(golem.getUniqueId(), 0);
                if (cd > 0) {
                    shootCooldown.put(golem.getUniqueId(), cd - 1);
                    continue;
                }

                // Dispara la bola de nieve hacia el objetivo
                Location from = golem.getEyeLocation();
                Vector dir = target.getEyeLocation().toVector().subtract(from.toVector()).normalize();
                Snowball sb = world.spawn(from.clone().add(dir.clone().multiply(0.8)), Snowball.class);
                sb.setShooter(golem);
                sb.setVelocity(dir.multiply(1.6));
                if (pdc.getOrDefault(fireAspectKey, PersistentDataType.BYTE, (byte) 0) == 1) {
                    sb.setFireTicks(100);
                }

                // 0 = cada 0.5s (Torreta), 3 = cada 2.0s (Vigilante)
                shootCooldown.put(golem.getUniqueId(), turret ? 0 : 3);
            }
        }
    }

    @EventHandler
    public void onBlockInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) return;
        Block block = event.getClickedBlock();
        if (block.getType() != Material.PACKED_ICE) return;

        Location loc = block.getLocation();
        if (pendingRespawns.containsKey(loc)) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(ChatColor.AQUA + "[SnowGolemGuard] Reaparecerá en " + pendingRespawns.get(loc).secondsLeft() + "s.");
            return;
        }

        UUID golemId = blockToGolem.get(loc);
        if (golemId == null || !(Bukkit.getEntity(golemId) instanceof Snowman golem)) return;

        Player player = event.getPlayer();
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        String ownerStr = pdc.get(ownerKey, PersistentDataType.STRING);
        String ownerName = pdc.getOrDefault(ownerNameKey, PersistentDataType.STRING, "Desconocido");

        if (ownerStr == null || !ownerStr.equals(player.getUniqueId().toString())) {
            player.sendMessage(ChatColor.RED + "[SnowGolemGuard] Este bloque pertenece a " + ChatColor.YELLOW + ownerName + ChatColor.RED + ".");
            return;
        }

        event.setCancelled(true);
        openMainMenu(player, golem, loc);
    }

    private void openMainMenu(Player player, Snowman golem, Location blockLoc) {
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        String ownerName = pdc.getOrDefault(ownerNameKey, PersistentDataType.STRING, player.getName());
        int radius = pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24);
        double dmg = pdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 2.0);
        boolean turret = pdc.getOrDefault(turretModeKey, PersistentDataType.BYTE, (byte) 1) == 1;
        boolean follow = pdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0) == 1;
        String bl = pdc.getOrDefault(blacklistKey, PersistentDataType.STRING, "");

        Inventory inv = Bukkit.createInventory(null, 27, ChatColor.DARK_AQUA + "Torreta de " + ownerName);

        inv.setItem(10, createItem(Material.SPYGLASS, ChatColor.AQUA + "Radio: " + radius + " bloques", ChatColor.GRAY + "Clic para cambiar (12 / 24 / 36)"));
        inv.setItem(11, createItem(Material.SNOWBALL, ChatColor.WHITE + "Daño: " + dmg + " (" + (dmg / 2.0) + "❤)", ChatColor.GRAY + "Clic para cambiar (2 / 3 / 5)"));
        inv.setItem(12, createItem(turret ? Material.DISPENSER : Material.IRON_BOOTS,
                ChatColor.YELLOW + "Modo: " + (turret ? ChatColor.AQUA + "TORRETA (Rápido)" : ChatColor.GREEN + "VIGILANTE (Móvil)"),
                ChatColor.GRAY + (turret ? "Fijo en el bloque, dispara cada 0.5s" : "Se mueve libre, dispara cada 2.0s")));
        inv.setItem(13, createItem(Material.ANVIL, ChatColor.LIGHT_PURPLE + "Mejoras de Hielo",
                ChatColor.GRAY + "Resistencia al fuego, aspecto ígneo,", ChatColor.GRAY + "arena de almas y vida extra"));
        inv.setItem(15, createItem(follow ? Material.LIME_DYE : Material.GRAY_DYE,
                ChatColor.YELLOW + "Modo Seguir: " + (follow ? ChatColor.GREEN + "ON" : ChatColor.RED + "OFF"),
                ChatColor.GRAY + "Solo activo en modo Vigilante"));
        inv.setItem(16, createItem(Material.PAPER, ChatColor.GOLD + "Blacklist",
                ChatColor.GRAY + (bl.isEmpty() ? "Vacía" : bl), ChatColor.YELLOW + "Clic para añadir/quitar jugador"));
        inv.setItem(22, createItem(Material.PACKED_ICE, ChatColor.GREEN + "Guardar Torreta en Bloque",
                ChatColor.GRAY + "Conserva todas las mejoras"));

        openMenuBlock.put(player.getUniqueId(), blockLoc);
        player.openInventory(inv);
    }

    private void openUpgradeMenu(Player player, Snowman golem, Location blockLoc) {
        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        double maxHp = pdc.getOrDefault(maxHealthKey, PersistentDataType.DOUBLE, 20.0);
        boolean fireResist = pdc.getOrDefault(fireResistKey, PersistentDataType.BYTE, (byte) 0) == 1;
        boolean fireAspect = pdc.getOrDefault(fireAspectKey, PersistentDataType.BYTE, (byte) 0) == 1;
        boolean soulSlow = pdc.getOrDefault(soulSlowKey, PersistentDataType.BYTE, (byte) 0) == 1;

        Inventory inv = Bukkit.createInventory(null, 27, ChatColor.DARK_PURPLE + "Mejoras de Hielo");

        inv.setItem(10, createItem(Material.SNOW_BLOCK, ChatColor.WHITE + "Vida: " + (int) maxHp + " / 60",
                ChatColor.GRAY + "Clic: consume 1 Bloque de Nieve (+10 vida)"));
        inv.setItem(12, createItem(Material.MAGMA_CREAM,
                ChatColor.GOLD + "Resistencia al Fuego: " + (fireResist ? ChatColor.GREEN + "ACTIVA" : ChatColor.RED + "NO"),
                ChatColor.GRAY + (fireResist ? "Inmune a fuego, lava y calor" : "Clic: consume 1 Crema de Magma")));
        inv.setItem(14, createItem(Material.BLAZE_POWDER,
                ChatColor.RED + "Aspecto Ígneo: " + (fireAspect ? ChatColor.GREEN + "ACTIVO" : ChatColor.RED + "NO"),
                ChatColor.GRAY + (fireAspect ? "Las bolas queman por 3s" : "Clic: consume 1 Polvo de Blaze")));
        inv.setItem(16, createItem(Material.SOUL_SAND,
                ChatColor.DARK_AQUA + "Arena de Almas: " + (soulSlow ? ChatColor.GREEN + "ACTIVA" : ChatColor.RED + "NO"),
                ChatColor.GRAY + (soulSlow ? "Aplica Lentitud II por 3s" : "Clic: consume 1 Arena de Almas")));
        inv.setItem(22, createItem(Material.BARRIER, ChatColor.RED + "Volver"));

        openMenuBlock.put(player.getUniqueId(), blockLoc);
        player.openInventory(inv);
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        String title = event.getView().getTitle();
        boolean isMain = title.startsWith(ChatColor.DARK_AQUA + "Torreta de ");
        boolean isUpgrade = title.equals(ChatColor.DARK_PURPLE + "Mejoras de Hielo");
        if (!isMain && !isUpgrade) return;
        event.setCancelled(true);

        Location blockLoc = openMenuBlock.get(player.getUniqueId());
        if (blockLoc == null) return;
        UUID golemId = blockToGolem.get(blockLoc);
        if (golemId == null || !(Bukkit.getEntity(golemId) instanceof Snowman golem)) return;

        PersistentDataContainer pdc = golem.getPersistentDataContainer();
        int slot = event.getRawSlot();

        if (isMain) {
            if (slot == 10) {
                int r = pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24);
                pdc.set(radiusKey, PersistentDataType.INTEGER, (r == 12) ? 24 : (r == 24 ? 36 : 12));
                openMainMenu(player, golem, blockLoc);
            } else if (slot == 11) {
                double d = pdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 2.0);
                pdc.set(damageKey, PersistentDataType.DOUBLE, (d == 2.0) ? 3.0 : (d == 3.0 ? 5.0 : 2.0));
                openMainMenu(player, golem, blockLoc);
            } else if (slot == 12) {
                byte next = (byte) (pdc.getOrDefault(turretModeKey, PersistentDataType.BYTE, (byte) 1) == 1 ? 0 : 1);
                pdc.set(turretModeKey, PersistentDataType.BYTE, next);
                golem.setAI(next == 0);
                openMainMenu(player, golem, blockLoc);
            } else if (slot == 13) {
                openUpgradeMenu(player, golem, blockLoc);
            } else if (slot == 15) {
                byte f = pdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0);
                pdc.set(followKey, PersistentDataType.BYTE, (byte) (f == 1 ? 0 : 1));
                openMainMenu(player, golem, blockLoc);
            } else if (slot == 16) {
                player.closeInventory();
                editingBlacklist.put(player.getUniqueId(), blockLoc);
                player.sendMessage(ChatColor.YELLOW + "[SnowGolemGuard] Escribe el nombre del jugador para la Blacklist (o 'cancelar'):");
            } else if (slot == 22) {
                player.closeInventory();
                pickupGolemBlock(player, golem, blockLoc);
            }
        } else {
            if (slot == 10) {
                double maxHp = pdc.getOrDefault(maxHealthKey, PersistentDataType.DOUBLE, 20.0);
                if (maxHp >= 60.0) {
                    player.sendMessage(ChatColor.YELLOW + "[SnowGolemGuard] Vida máxima alcanzada (60).");
                    return;
                }
                if (consumeOne(player, Material.SNOW_BLOCK)) {
                    double newHp = Math.min(60.0, maxHp + 10.0);
                    pdc.set(maxHealthKey, PersistentDataType.DOUBLE, newHp);
                    AttributeInstance attr = golem.getAttribute(Attribute.MAX_HEALTH);
                    if (attr != null) attr.setBaseValue(newHp);
                    golem.setHealth(newHp);
                    openUpgradeMenu(player, golem, blockLoc);
                } else {
                    player.sendMessage(ChatColor.RED + "[SnowGolemGuard] Necesitas 1 Bloque de Nieve.");
                }
            } else if (slot == 12) {
                if (pdc.getOrDefault(fireResistKey, PersistentDataType.BYTE, (byte) 0) == 1) return;
                if (consumeOne(player, Material.MAGMA_CREAM)) {
                    pdc.set(fireResistKey, PersistentDataType.BYTE, (byte) 1);
                    player.sendMessage(ChatColor.GREEN + "[SnowGolemGuard] ¡Resistencia al fuego activada!");
                    openUpgradeMenu(player, golem, blockLoc);
                } else {
                    player.sendMessage(ChatColor.RED + "[SnowGolemGuard] Necesitas 1 Crema de Magma.");
                }
            } else if (slot == 14) {
                if (pdc.getOrDefault(fireAspectKey, PersistentDataType.BYTE, (byte) 0) == 1) return;
                if (consumeOne(player, Material.BLAZE_POWDER)) {
                    pdc.set(fireAspectKey, PersistentDataType.BYTE, (byte) 1);
                    player.sendMessage(ChatColor.GREEN + "[SnowGolemGuard] ¡Aspecto ígneo activado!");
                    openUpgradeMenu(player, golem, blockLoc);
                } else {
                    player.sendMessage(ChatColor.RED + "[SnowGolemGuard] Necesitas 1 Polvo de Blaze.");
                }
            } else if (slot == 16) {
                if (pdc.getOrDefault(soulSlowKey, PersistentDataType.BYTE, (byte) 0) == 1) return;
                if (consumeOne(player, Material.SOUL_SAND)) {
                    pdc.set(soulSlowKey, PersistentDataType.BYTE, (byte) 1);
                    player.sendMessage(ChatColor.GREEN + "[SnowGolemGuard] ¡Ralentización de Arena de Almas activada!");
                    openUpgradeMenu(player, golem, blockLoc);
                } else {
                    player.sendMessage(ChatColor.RED + "[SnowGolemGuard] Necesitas 1 Arena de Almas.");
                }
            } else if (slot == 22) {
                openMainMenu(player, golem, blockLoc);
            }
        }
    }

    private boolean consumeOne(Player player, Material mat) {
        ItemStack[] contents = player.getInventory().getContents();
        for (int i = 0; i < contents.length; i++) {
            ItemStack item = contents[i];
            if (item != null && item.getType() == mat) {
                if (item.getAmount() > 1) item.setAmount(item.getAmount() - 1);
                else player.getInventory().setItem(i, null);
                return true;
            }
        }
        return false;
    }

    @EventHandler
    public void onChat(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        if (!editingBlacklist.containsKey(player.getUniqueId())) return;
        event.setCancelled(true);

        Location blockLoc = editingBlacklist.remove(player.getUniqueId());
        String msg = event.getMessage().trim();
        if (msg.equalsIgnoreCase("cancelar")) return;

        Bukkit.getScheduler().runTask(this, () -> {
            UUID golemId = blockToGolem.get(blockLoc);
            if (golemId == null || !(Bukkit.getEntity(golemId) instanceof Snowman golem)) return;
            PersistentDataContainer pdc = golem.getPersistentDataContainer();
            String current = pdc.getOrDefault(blacklistKey, PersistentDataType.STRING, "");
            Set<String> list = new LinkedHashSet<>();
            if (!current.isEmpty()) {
                for (String s : current.split(",")) {
                    if (!s.trim().isEmpty()) list.add(s.trim().toLowerCase());
                }
            }
            String lower = msg.toLowerCase();
            if (list.contains(lower)) {
                list.remove(lower);
                player.sendMessage(ChatColor.GREEN + "[SnowGolemGuard] " + msg + " quitado de la Blacklist.");
            } else {
                list.add(lower);
                player.sendMessage(ChatColor.RED + "[SnowGolemGuard] " + msg + " añadido a la Blacklist.");
            }
            pdc.set(blacklistKey, PersistentDataType.STRING, String.join(",", list));
        });
    }

    private void pickupGolemBlock(Player player, Snowman golem, Location blockLoc) {
        PersistentDataContainer gpdc = golem.getPersistentDataContainer();
        String ownerName = gpdc.getOrDefault(ownerNameKey, PersistentDataType.STRING, player.getName());

        ItemStack item = createItem(Material.PACKED_ICE, ChatColor.AQUA + "Torreta de Hielo Portátil",
                ChatColor.YELLOW + "Dueño: " + ChatColor.WHITE + ownerName);
        ItemMeta meta = item.getItemMeta();
        PersistentDataContainer ipdc = meta.getPersistentDataContainer();
        ipdc.set(blockItemKey, PersistentDataType.BYTE, (byte) 1);
        ipdc.set(radiusKey, PersistentDataType.INTEGER, gpdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24));
        ipdc.set(damageKey, PersistentDataType.DOUBLE, gpdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 2.0));
        ipdc.set(maxHealthKey, PersistentDataType.DOUBLE, gpdc.getOrDefault(maxHealthKey, PersistentDataType.DOUBLE, 20.0));
        ipdc.set(followKey, PersistentDataType.BYTE, gpdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0));
        ipdc.set(blacklistKey, PersistentDataType.STRING, gpdc.getOrDefault(blacklistKey, PersistentDataType.STRING, ""));
        ipdc.set(turretModeKey, PersistentDataType.BYTE, gpdc.getOrDefault(turretModeKey, PersistentDataType.BYTE, (byte) 1));
        ipdc.set(fireResistKey, PersistentDataType.BYTE, gpdc.getOrDefault(fireResistKey, PersistentDataType.BYTE, (byte) 0));
        ipdc.set(fireAspectKey, PersistentDataType.BYTE, gpdc.getOrDefault(fireAspectKey, PersistentDataType.BYTE, (byte) 0));
        ipdc.set(soulSlowKey, PersistentDataType.BYTE, gpdc.getOrDefault(soulSlowKey, PersistentDataType.BYTE, (byte) 0));
        item.setItemMeta(meta);

        forcedTarget.remove(golem.getUniqueId());
        shootCooldown.remove(golem.getUniqueId());
        golemToBlock.remove(golem.getUniqueId());
        removeBlockLabel(blockLoc);
        blockToGolem.remove(blockLoc);
        blockLoc.getBlock().setType(Material.AIR);
        golem.remove();

        player.getInventory().addItem(item);
    }

    @EventHandler
    public void onPlaceBlock(BlockPlaceEvent event) {
        ItemStack item = event.getItemInHand();
        if (!item.hasItemMeta()) return;
        PersistentDataContainer ipdc = item.getItemMeta().getPersistentDataContainer();
        if (!ipdc.has(blockItemKey, PersistentDataType.BYTE)) return;

        Block placed = event.getBlockPlaced();
        Player player = event.getPlayer();
        Snowman golem = (Snowman) placed.getWorld().spawnEntity(placed.getLocation().add(0.5, 1.0, 0.5), EntityType.SNOW_GOLEM);

        initGolemData(
                golem,
                player.getUniqueId().toString(),
                player.getName(),
                ipdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24),
                ipdc.getOrDefault(damageKey, PersistentDataType.DOUBLE, 2.0),
                ipdc.getOrDefault(maxHealthKey, PersistentDataType.DOUBLE, 20.0),
                ipdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0),
                ipdc.getOrDefault(blacklistKey, PersistentDataType.STRING, ""),
                ipdc.getOrDefault(turretModeKey, PersistentDataType.BYTE, (byte) 1),
                ipdc.getOrDefault(fireResistKey, PersistentDataType.BYTE, (byte) 0),
                ipdc.getOrDefault(fireAspectKey, PersistentDataType.BYTE, (byte) 0),
                ipdc.getOrDefault(soulSlowKey, PersistentDataType.BYTE, (byte) 0)
        );
        linkGolemToBlock(golem, placed.getLocation(), player.getName());
    }

    @EventHandler
    public void onBreakBlock(BlockBreakEvent event) {
        Location loc = event.getBlock().getLocation();
        if (pendingRespawns.containsKey(loc)) {
            RespawnData d = pendingRespawns.get(loc);
            if (d.ownerId().equals(event.getPlayer().getUniqueId().toString())) {
                pendingRespawns.remove(loc);
                removeBlockLabel(loc);
            } else {
                event.setCancelled(true);
            }
            return;
        }
        if (!blockToGolem.containsKey(loc)) return;
        UUID golemId = blockToGolem.get(loc);
        if (Bukkit.getEntity(golemId) instanceof Snowman golem) {
            String ownerStr = golem.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
            if (ownerStr != null && ownerStr.equals(event.getPlayer().getUniqueId().toString())) {
                event.setDropItems(false);
                pickupGolemBlock(event.getPlayer(), golem, loc);
            } else {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onCombat(EntityDamageByEntityEvent event) {
        LivingEntity attackerEntity = null;
        if (event.getDamager() instanceof LivingEntity le) attackerEntity = le;
        else if (event.getDamager() instanceof Projectile proj && proj.getShooter() instanceof LivingEntity le) attackerEntity = le;

        if (attackerEntity instanceof Player attacker && event.getEntity() instanceof LivingEntity victim) {
            triggerOwnerGolems(attacker, victim);
        }
        if (event.getEntity() instanceof Player victim && attackerEntity != null) {
            triggerOwnerGolems(victim, attackerEntity);
        }
    }

    private void triggerOwnerGolems(Player owner, LivingEntity target) {
        if (owner == null || target == null || target.equals(owner)) return;
        UUID ownerId = owner.getUniqueId();
        if (target instanceof Snowman sg) {
            String targetOwner = sg.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
            if (targetOwner != null && targetOwner.equals(ownerId.toString())) return;
        }

        for (Snowman golem : owner.getWorld().getEntitiesByClass(Snowman.class)) {
            if (golem.equals(target)) continue;
            PersistentDataContainer pdc = golem.getPersistentDataContainer();
            String savedOwner = pdc.get(ownerKey, PersistentDataType.STRING);
            if (savedOwner != null && savedOwner.equals(ownerId.toString())) {
                int r = pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24);
                if (golem.getLocation().distanceSquared(owner.getLocation()) <= r * r) {
                    forcedTarget.put(golem.getUniqueId(), target.getUniqueId());
                    golem.setTarget(target);
                }
            }
        }
    }

    private void tickGolems() {
        for (World world : Bukkit.getWorlds()) {
            for (Snowman golem : world.getEntitiesByClass(Snowman.class)) {
                PersistentDataContainer pdc = golem.getPersistentDataContainer();
                String ownerStr = pdc.get(ownerKey, PersistentDataType.STRING);
                if (ownerStr == null) continue;

                int radius = pdc.getOrDefault(radiusKey, PersistentDataType.INTEGER, 24);
                boolean turret = pdc.getOrDefault(turretModeKey, PersistentDataType.BYTE, (byte) 1) == 1;
                boolean follow = pdc.getOrDefault(followKey, PersistentDataType.BYTE, (byte) 0) == 1;
                String blStr = pdc.getOrDefault(blacklistKey, PersistentDataType.STRING, "");

                if (!turret && follow) {
                    Player owner = Bukkit.getPlayer(UUID.fromString(ownerStr));
                    if (owner != null && owner.isOnline() && owner.getWorld().equals(golem.getWorld())) {
                        if (golem.getLocation().distanceSquared(owner.getLocation()) > 14 * 14) {
                            golem.teleport(owner.getLocation());
                        }
                    }
                }

                UUID fId = forcedTarget.get(golem.getUniqueId());
                if (fId != null) {
                    Entity fEntity = Bukkit.getEntity(fId);
                    if (fEntity instanceof LivingEntity le && !le.isDead()
                            && le.getWorld().equals(golem.getWorld())
                            && le.getLocation().distanceSquared(golem.getLocation()) <= radius * radius) {
                        if (!(le instanceof Player p) || (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE)) {
                            golem.setTarget(le);
                            continue;
                        }
                    }
                    forcedTarget.remove(golem.getUniqueId());
                }

                if (!blStr.isEmpty()) {
                    Set<String> bl = new HashSet<>();
                    for (String name : blStr.split(",")) {
                        if (!name.trim().isEmpty()) bl.add(name.trim().toLowerCase());
                    }
                    for (Entity e : golem.getNearbyEntities(radius, radius, radius)) {
                        if (e instanceof Player p && (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE)) {
                            if (bl.contains(p.getName().toLowerCase())) {
                                forcedTarget.put(golem.getUniqueId(), p.getUniqueId());
                                golem.setTarget(p);
                                break;
                            }
                        }
                    }
                }
            }
        }
    }

    private ItemStack createItem(Material mat, String name, String... lore) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        if (lore.length > 0) meta.setLore(Arrays.asList(lore));
        item.setItemMeta(meta);
        return item;
    }
}
