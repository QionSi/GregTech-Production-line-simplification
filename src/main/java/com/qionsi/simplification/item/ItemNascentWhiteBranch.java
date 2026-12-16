package com.qionsi.simplification.item;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.SharedMonsterAttributes;
import net.minecraft.entity.ai.attributes.AttributeModifier;
import net.minecraft.entity.ai.attributes.IAttributeInstance;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.EnumRarity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.server.S06PacketUpdateHealth;
import net.minecraft.potion.Potion;
import net.minecraft.potion.PotionEffect;
import net.minecraft.util.ChunkCoordinates;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.FoodStats;
import net.minecraft.util.MathHelper;
import net.minecraft.util.StatCollector;

import com.qionsi.simplification.MyMod;

import baubles.api.BaubleType;
import baubles.api.BaublesApi;
import baubles.api.IBauble;
import thaumcraft.api.research.ResearchCategories;
import thaumcraft.api.research.ResearchCategoryList;
import thaumcraft.common.Thaumcraft;
import thaumcraft.common.lib.network.PacketHandler;
import thaumcraft.common.lib.network.playerdata.PacketSyncWarp;
import thaumcraft.common.lib.research.PlayerKnowledge;
import thaumcraft.common.lib.research.ResearchManager;

/**
 * 初生白枝 / Nascent White Branch: a belt bauble that turns its wearer into something that cannot die.
 *
 * <h2>What it does while worn</h2>
 *
 * <ul>
 * <li>every Thaumcraft research is completed for the wearer;</li>
 * <li>temporary warp is pinned at {@value #WARP_TEMP}, sticky and permanent warp at 0;</li>
 * <li>no damage is taken at all - {@link com.qionsi.simplification.event.BaubleEventHandler} cancels it, which also
 * covers {@code /kill}, because 1.7.10's kill command is an ordinary {@code attackEntityFrom};</li>
 * <li>armour 40 (through {@link com.qionsi.simplification.mixins.MixinEntityPlayer}), maximum health
 * {@value #HEALTH} and food {@value #FOOD};</li>
 * <li>a fixed set of buffs, and every bad potion effect is removed again as soon as it appears;</li>
 * <li>creative flight;</li>
 * <li>a fall into the void (below {@value #VOID_RESCUE_Y}) is undone by teleporting back to the surface;</li>
 * <li>the inventory survives death, should anything ever manage to kill the wearer.</li>
 * </ul>
 *
 * <p>
 * Everything except the armour is re-applied on every tick and taken back on unequip, so the player's own numbers are
 * only borrowed, never permanently rewritten.
 */
public class ItemNascentWhiteBranch extends Item implements IBauble {

    /** Armour points the wearer is given, i.e. the value {@code getTotalArmorValue()} is fixed to. */
    public static final int ARMOR = 40;

    /** Maximum health the wearer is given. */
    public static final int HEALTH = 100;

    /** Food level the wearer is given. */
    public static final int FOOD = 40;

    /** Temporary warp the wearer is pinned to; the other two warps are pinned to zero. */
    /** Set once when the Baubles inventory cannot be read, so the per-tick scan does not log a trace every tick. */
    private static final java.util.concurrent.atomic.AtomicBoolean baubleFailureReported = new java.util.concurrent.atomic.AtomicBoolean();

    public static final int WARP_TEMP = 30;

    /**
     * 永久 and sticky warp last written per player, so a tick that changed neither can be skipped.
     * <p>
     * Keyed by player name rather than by entity because the knowledge store is keyed that way too; the entry is
     * dropped when the branch is taken off so putting it back on pins the warp again.
     */
    private static final java.util.Map<String, int[]> LAST_SEEN_WARP = new java.util.concurrent.ConcurrentHashMap<>();

    private static final UUID HEALTH_MODIFIER_ID = UUID.fromString("3d1c8a52-6f47-4c1e-9b2e-5a7c4f0d8b31");
    private static final String HEALTH_MODIFIER_NAME = "Nascent White Branch";

    private static final int BUFF_DURATION = 400;
    private static final int BUFF_REFRESH_BELOW = 300;
    private static final int RESEARCH_INTERVAL = 100;
    private static final int VOID_RESCUE_Y = -64;

    /** The buffs the wearer is given: III, III, II, II, II, then the single level ones. */
    private static final Potion[] BUFFS = { Potion.resistance, Potion.regeneration, Potion.digSpeed, Potion.moveSpeed,
        Potion.jump, Potion.nightVision, Potion.waterBreathing, Potion.fireResistance, Potion.damageBoost };

    private static final int[] BUFF_AMPLIFIERS = { 2, 2, 1, 1, 1, 0, 0, 0, 2 };

    private static final int DESCRIPTION_LINES = 5;
    private static final int EFFECT_LINES = 7;

    /** Cache of the last worn check, so the armour Mixin does not walk the bauble inventory on every frame. */
    private static EntityPlayer cachedPlayer;
    private static int cachedTick = Integer.MIN_VALUE;
    private static boolean cachedWorn;

    public ItemNascentWhiteBranch() {
        setUnlocalizedName("simplification.nascentWhiteBranch");
        setTextureName(MyMod.MODID + ":nascent_white_branch");
        setMaxStackSize(1);
        setCreativeTab(CreativeTabs.tabMisc);
    }

    /**
     * @return whether {@code player} is wearing the branch in one of their bauble slots
     */
    public static boolean isWorn(EntityPlayer player) {
        if (player == null) return false;
        if (player == cachedPlayer && player.ticksExisted == cachedTick) return cachedWorn;
        boolean worn = scanForBranch(player);
        cachedPlayer = player;
        cachedTick = player.ticksExisted;
        cachedWorn = worn;
        return worn;
    }

    private static boolean scanForBranch(EntityPlayer player) {
        try {
            IInventory baubles = BaublesApi.getBaubles(player);
            if (baubles == null) return false;
            for (int slot = 0; slot < baubles.getSizeInventory(); slot++) {
                ItemStack stack = baubles.getStackInSlot(slot);
                if (stack != null && stack.getItem() == ModItems.nascentWhiteBranch) return true;
            }
        } catch (Throwable t) {
            // Baubles is reached through a reflective helper; if it is ever unhappy, the branch is simply not worn.
            // This runs every tick, so the failure is reported once - the trace is dropped from the message for the
            // same reason: log4j walks the frames to format it, and that is not worth doing once per tick.
            if (baubleFailureReported.compareAndSet(false, true)) {
                MyMod.LOG.debug(
                    "Could not read the bauble inventory of " + player.getCommandSenderName()
                        + "; the Nascent White Branch will be treated as not worn. This is reported once.",
                    t);
            }
        }
        return false;
    }

    @Override
    public BaubleType getBaubleType(ItemStack stack) {
        return BaubleType.BELT;
    }

    @Override
    public boolean canEquip(ItemStack stack, EntityLivingBase player) {
        return true;
    }

    @Override
    public boolean canUnequip(ItemStack stack, EntityLivingBase player) {
        return true;
    }

    @Override
    public EnumRarity getRarity(ItemStack stack) {
        return EnumRarity.epic;
    }

    @Override
    public void onEquipped(ItemStack stack, EntityLivingBase entity) {
        if (entity instanceof EntityPlayer && !entity.worldObj.isRemote) {
            applyEffects((EntityPlayer) entity, true);
        }
    }

    @Override
    public void onUnequipped(ItemStack stack, EntityLivingBase entity) {
        if (entity instanceof EntityPlayer && !entity.worldObj.isRemote) {
            removeEffects((EntityPlayer) entity);
        }
    }

    @Override
    public void onWornTick(ItemStack stack, EntityLivingBase entity) {
        if (entity instanceof EntityPlayer && !entity.worldObj.isRemote) {
            applyEffects((EntityPlayer) entity, false);
        }
    }

    @SuppressWarnings("unchecked")
    @Override
    public void addInformation(ItemStack stack, EntityPlayer player, List list, boolean advanced) {
        addLocalised(
            list,
            "simplification.tooltip.nascentWhiteBranch.desc.",
            DESCRIPTION_LINES,
            EnumChatFormatting.GRAY,
            true);
        list.add("");
        addLocalised(
            list,
            "simplification.tooltip.nascentWhiteBranch.effect.",
            EFFECT_LINES,
            EnumChatFormatting.GOLD,
            false);
    }

    private static void addLocalised(List<String> list, String prefix, int count, EnumChatFormatting colour,
        boolean italic) {
        String style = colour.toString() + (italic ? EnumChatFormatting.ITALIC.toString() : "");
        for (int line = 1; line <= count; line++) {
            String key = prefix + line;
            if (!StatCollector.canTranslate(key)) continue;
            list.add(style + StatCollector.translateToLocal(key));
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Effects
    // ---------------------------------------------------------------------------------------------------------------

    /** Which effects have already reported a failure, so each one is noisy exactly once. */
    private static final java.util.Set<String> failedEffects = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Set after the first failure so a broken tick cannot flood the log. */
    private static boolean effectsFailureReported;

    /** Players whose {@code allowFlying} was switched on by this item, so taking it off only undoes its own grant. */
    private static final java.util.Set<String> FLIGHT_GRANTED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static void applyEffects(EntityPlayer player, boolean justEquipped) {
        // Each effect is guarded on its own. They used to share one try, and the "report once" flag below then hid
        // every later failure - which is exactly what makes "it works in single player but half works on a server"
        // impossible to diagnose from a server log: single player hides the failure behind a client that happens to
        // coincide, a dedicated server does not.
        runEffect(player, "keepAlive", () -> keepAlive(player));
        runEffect(player, "keepFed", () -> keepFed(player));
        runEffect(player, "keepFlying", () -> keepFlying(player));
        runEffect(player, "keepBuffed", () -> keepBuffed(player));
        runEffect(player, "keepWarp", () -> keepWarp(player, justEquipped));
        if (justEquipped || player.ticksExisted % RESEARCH_INTERVAL == 0) {
            runEffect(player, "unlockAllResearch", () -> unlockAllResearch(player));
        }
        runEffect(player, "rescueFromTheVoid", () -> rescueFromTheVoid(player));
    }

    /**
     * Runs one effect and reports a failure under its own name, at most once per effect.
     * <p>
     * This runs every tick for every wearer, so the full trace is only ever printed once per effect - but the name is
     * what matters, because it says which of the effects is the one that does not work on a dedicated server.
     */
    private static void runEffect(EntityPlayer player, String name, Runnable effect) {
        try {
            effect.run();
        } catch (Throwable t) {
            if (failedEffects.add(name)) {
                MyMod.LOG.error(
                    "The Nascent White Branch could not apply '" + name
                        + "' to "
                        + player.getCommandSenderName()
                        + "; it will keep retrying every tick, but this is the only time '"
                        + name
                        + "' is reported.",
                    t);
            }
        }
    }

    private static void removeEffects(EntityPlayer player) {
        // Forget what the warp was pinned to, so putting the branch back on pins it again.
        LAST_SEEN_WARP.remove(player.getCommandSenderName());
        try {
            IAttributeInstance health = player.getEntityAttribute(SharedMonsterAttributes.maxHealth);
            AttributeModifier healthModifier = health.getModifier(HEALTH_MODIFIER_ID);
            if (healthModifier != null) health.removeModifier(healthModifier);
            if (player.getHealth() > player.getMaxHealth()) player.setHealth(player.getMaxHealth());
        } catch (Throwable t) {
            MyMod.LOG.error("The Nascent White Branch could not take its health bonus back.", t);
        }

        // Flight is taken back only when this item was the one that granted it. Players who could already fly from
        // another bauble or piece of equipment keep it.
        boolean grantedByBranch = FLIGHT_GRANTED.remove(player.getCommandSenderName());
        if (grantedByBranch && !player.capabilities.isCreativeMode) {
            player.capabilities.allowFlying = false;
            player.capabilities.isFlying = false;
            player.sendPlayerAbilities();
        }
    }

    /** Health to {@value #HEALTH}, topped up every tick; this is also the net under a direct "set health to zero". */
    private static void keepAlive(EntityPlayer player) {
        IAttributeInstance maxHealth = player.getEntityAttribute(SharedMonsterAttributes.maxHealth);
        double bonus = HEALTH - maxHealth.getBaseValue();
        AttributeModifier modifier = maxHealth.getModifier(HEALTH_MODIFIER_ID);
        if (modifier == null || modifier.getAmount() != bonus) {
            if (modifier != null) maxHealth.removeModifier(modifier);
            maxHealth.applyModifier(new AttributeModifier(HEALTH_MODIFIER_ID, HEALTH_MODIFIER_NAME, bonus, 0));
        }
        if (player.getHealth() < player.getMaxHealth()) player.setHealth(player.getMaxHealth());
    }

    /**
     * Food to {@value #FOOD}: level and saturation, every tick.
     * <p>
     * {@code FoodStats.getSaturationLevel()} and {@code setFoodSaturationLevel(float)} are
     * {@code @SideOnly(Side.CLIENT)} in 1.7.10, so the server build does not contain them at all - calling them there
     * throws {@code NoSuchMethodError} on every tick. That is what filled the log: the call sites were wrapped in the
     * per-tick catch in {@link #applyEffects}, so every tick wrote a full stack trace and a minute of it came to
     * hundreds of megabytes.
     * <p>
     * The {@code saturationLevel} field itself exists on both sides, so it is written through reflection instead. The
     * food level alone is still set the normal way, and if the field cannot be reached the saturation is simply left
     * where it is rather than throwing.
     */
    private static void keepFed(EntityPlayer player) {
        FoodStats stats = player.getFoodStats();
        boolean changed = false;
        int level = foodLevel(stats);
        if (level >= 0 && level != FOOD) {
            if (applyFoodLevel(stats, FOOD)) changed = true;
        }
        float saturation = saturation(stats);
        if (saturation >= 0.0F && saturation < FOOD) {
            if (setSaturation(stats, FOOD)) changed = true;
        }
        if (changed) syncFood(player, stats);
    }

    /**
     * Tells the client about the food values that were just written.
     * <p>
     * On a dedicated server this is what makes 饱食度 actually show up. 1.7.10 keeps the client's hunger bar up to date
     * with {@code S06PacketUpdateHealth}, which {@code PlayerFoodStats} sends from its own update hook when it notices
     * a
     * change. Writing {@code foodSaturationLevel} through reflection bypasses that hook, so the field moves on the
     * server and the client never hears about it - the symptom is "food level is restored but saturation is not",
     * or, when both are written, "it works in single player but not on a server".
     * <p>
     * The packet carries health as well, because the client replaces all three values at once; passing the current
     * health keeps it consistent with the {@code keepAlive} bonus.
     */
    private static void syncFood(EntityPlayer player, FoodStats stats) {
        if (!(player instanceof EntityPlayerMP)) return;
        EntityPlayerMP serverPlayer = (EntityPlayerMP) player;
        float saturation = saturation(stats);
        if (saturation < 0.0F) saturation = 0.0F;
        try {
            serverPlayer.playerNetServerHandler.sendPacket(
                new S06PacketUpdateHealth(serverPlayer.getHealth(), Math.max(0, foodLevel(stats)), saturation));
        } catch (Throwable t) {
            MyMod.LOG.warn("Could not sync the food values of " + player.getCommandSenderName(), t);
        }
    }

    /**
     * 饱食度字段,按"实际类"查找。
     * <p>
     * 1.7.10 keeps the authoritative hunger values on {@code PlayerFoodStats}, the subclass a server player uses, and
     * that subclass <b>redeclares</b> {@code foodLevel} and {@code foodSaturationLevel}, shadowing the ones on
     * {@code FoodStats}. Looking the field up on {@code FoodStats.class} - which is what an earlier version did -
     * writes
     * a copy nobody reads: the server's numbers never move and the hunger bar never fills, on a dedicated server only.
     * <p>
     * So the lookup starts at {@code stats.getClass()} and walks up. The first match is the most derived class, which
     * is
     * the one the game actually reads.
     * <p>
     * The name is {@code foodSaturationLevel} in MCP and {@code field_75125_b} in the obfuscated runtime; both are
     * tried so the same jar works in a dev environment and in a pack.
     */
    private static Field saturationField(Class<?> owner) {
        for (Class<?> type = owner; type != null && type != Object.class; type = type.getSuperclass()) {
            for (String name : new String[] { "foodSaturationLevel", "field_75125_b" }) {
                try {
                    Field field = type.getDeclaredField(name);
                    field.setAccessible(true);
                    return field;
                } catch (Throwable ignored) {
                    // try the next name, then the superclass
                }
            }
        }
        return null;
    }

    /**
     * {@code FoodStats.foodLevel}, again looked up on the concrete class first.
     * <p>
     * {@code setFoodLevel(int)} is safe to call in a dev environment but the method is not present on both sides in
     * every
     * mapping, and a {@code NoSuchMethodError} thrown here used to take the whole effect with it. Writing the field
     * directly avoids depending on which methods survived the client-only stripping.
     */
    private static Field foodLevelField(Class<?> owner) {
        for (Class<?> type = owner; type != null && type != Object.class; type = type.getSuperclass()) {
            for (String name : new String[] { "foodLevel", "field_75117_a" }) {
                try {
                    Field field = type.getDeclaredField(name);
                    field.setAccessible(true);
                    return field;
                } catch (Throwable ignored) {
                    // try the next name, then the superclass
                }
            }
        }
        return null;
    }

    /** Reads the wearer's food level, or {@code -1} when the field cannot be reached. */
    private static int foodLevel(FoodStats stats) {
        Field field = foodLevelField(stats.getClass());
        if (field == null) return -1;
        try {
            return field.getInt(stats);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /**
     * Writes the wearer's food level by calling {@code setFoodLevel} / {@code func_75114_a} on the concrete class.
     * <p>
     * Writing the {@code foodLevel} field directly was tried and is wrong: the obfuscated name guessed for it does not
     * correspond to that field in every mapping, and writing the wrong int slot left the wearer with an empty hunger
     * bar. Calling the method is safer - the server player's {@code PlayerFoodStats} overrides it, so the lookup finds
     * a
     * real method even though {@code FoodStats.func_75114_a} itself was stripped from the server build.
     */
    private static boolean applyFoodLevel(FoodStats stats, int value) {
        for (Class<?> type = stats.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (String name : new String[] { "setFoodLevel", "func_75114_a" }) {
                try {
                    java.lang.reflect.Method method = type.getDeclaredMethod(name, int.class);
                    method.setAccessible(true);
                    method.invoke(stats, value);
                    return true;
                } catch (Throwable ignored) {
                    // try the next name, then the superclass
                }
            }
        }
        return false;
    }

    /** Reads the wearer's saturation, or {@code -1} when the field cannot be reached. */
    private static float saturation(FoodStats stats) {
        Field field = saturationField(stats.getClass());
        if (field == null) return -1.0F;
        try {
            return field.getFloat(stats);
        } catch (Throwable ignored) {
            return -1.0F;
        }
    }

    /** Writes the wearer's saturation, returning false when it could not be reached. */
    private static boolean setSaturation(FoodStats stats, float value) {
        Field field = saturationField(stats.getClass());
        if (field == null) return false;
        try {
            field.setFloat(stats, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Creative flight, handed out once and then left alone. */
    private static void keepFlying(EntityPlayer player) {
        if (!player.capabilities.allowFlying) {
            player.capabilities.allowFlying = true;
            FLIGHT_GRANTED.add(player.getCommandSenderName());
            player.sendPlayerAbilities();
        }
    }

    /**
     * 判断一个药水效果是不是"坏的"。
     * <p>
     * {@code Potion.isBadEffect()} is {@code @SideOnly(Side.CLIENT)} in 1.7.10, so the server build does not contain it
     * at all - calling it threw {@code NoSuchMethodError: Potion.func_76398_f()} every tick and took the rest of the
     * effect list with it. The vanilla harmful effects are therefore listed by id, which is stable.
     * <p>
     * Ids not in this set are left alone. That means a harmful effect added by another mod is not removed; the
     * alternative is to reflect into {@code Potion} for a client-only flag, which is exactly what broke before.
     */
    private static boolean isBadPotion(int id) {
        switch (id) {
            case 2: // Slowness
            case 4: // Mining Fatigue
            case 7: // Instant Damage
            case 9: // Nausea
            case 15: // Blindness
            case 17: // Hunger
            case 18: // Weakness
            case 19: // Poison
            case 20: // Wither
                return true;
            default:
                return false;
        }
    }

    /** The fixed buffs, plus the removal of every bad potion effect. */
    private static void keepBuffed(EntityPlayer player) {
        for (int i = 0; i < BUFFS.length; i++) {
            PotionEffect active = player.getActivePotionEffect(BUFFS[i]);
            if (active == null || active.getDuration() < BUFF_REFRESH_BELOW
                || active.getAmplifier() != BUFF_AMPLIFIERS[i]) {
                player.addPotionEffect(new PotionEffect(BUFFS[i].id, BUFF_DURATION, BUFF_AMPLIFIERS[i], true));
            }
        }
        for (PotionEffect effect : new ArrayList<>(player.getActivePotionEffects())) {
            if (isBadPotion(effect.getPotionID())) player.removePotionEffect(effect.getPotionID());
        }
    }

    /**
     * 临时扭曲钉在 {@value #WARP_TEMP}，粘性与永久扭曲清零。
     * <p>
     * Pinned only when the branch is first worn and then only when a warp change is detected - the previous version
     * compared against the target every tick, but temporary warp <em>decays on its own</em>, so
     * {@code getWarpTemp() != WARP_TEMP} was true almost every second. Each of those wrote the value back and sent
     * three sync packets, which is what made Thaumcraft spam the warp notice in the corner.
     * <p>
     * Decay is deliberately not treated as a change: re-pinning it would just restart the same loop. Only permanent and
     * sticky warp are watched, because those are what other Thaumcraft content adds and what the branch exists to
     * suppress.
     */
    private static void keepWarp(EntityPlayer player, boolean justEquipped) {
        PlayerKnowledge knowledge = Thaumcraft.proxy.getPlayerKnowledge();
        if (knowledge == null) return;
        String name = player.getCommandSenderName();

        int permanent = knowledge.getWarpPerm(name);
        int sticky = knowledge.getWarpSticky(name);
        int temporary = knowledge.getWarpTemp(name);
        int[] last = LAST_SEEN_WARP.get(name);

        // Temporary warp decays on its own, so it is topped up only once it has fallen below half the target. Watching
        // it every tick was what used to spam the client with warp notices; letting it decay all the way to zero was
        // the
        // opposite mistake - 临时扭曲 is supposed to stay near 30, not drain to nothing. Half the target is the middle
        // ground: it never reaches zero, and a refill happens only every 15 points of decay.
        boolean temporaryLow = temporary < WARP_TEMP / 2;

        // Nothing to do on a tick where nothing we watch has moved and the branch was already worn.
        boolean changed = justEquipped || last == null || last[0] != permanent || last[1] != sticky || temporaryLow;
        if (!changed) return;

        knowledge.setWarpTemp(name, WARP_TEMP);
        knowledge.setWarpPerm(name, 0);
        knowledge.setWarpSticky(name, 0);
        LAST_SEEN_WARP.put(name, new int[] { 0, 0 });
        syncWarp(player);
    }

    /**
     * Sends the three warp values Thaumcraft syncs - permanent (0), sticky (1) and temporary (2) - to the client. The
     * packet reads the value out of the knowledge itself, so it only has to be sent after a change.
     */
    private static void syncWarp(EntityPlayer player) {
        if (!(player instanceof EntityPlayerMP)) return;
        EntityPlayerMP serverPlayer = (EntityPlayerMP) player;
        for (byte type = 0; type <= 2; type++) {
            PacketHandler.INSTANCE.sendTo(new PacketSyncWarp(player, type), serverPlayer);
        }
    }

    /** Completes every research the wearer does not have yet. */
    private static void unlockAllResearch(EntityPlayer player) {
        ResearchManager manager = Thaumcraft.proxy.getResearchManager();
        if (manager == null) return;
        String name = player.getCommandSenderName();
        int unlocked = 0;
        for (ResearchCategoryList category : ResearchCategories.researchCategories.values()) {
            for (String key : category.research.keySet()) {
                // Keys starting with `!` are the notes Thaumcraft keeps for its own bookkeeping, not real research.
                if (key == null || key.isEmpty() || key.charAt(0) == '!') continue;
                if (ResearchManager.isResearchComplete(name, key)) continue;
                try {
                    manager.completeResearch(player, key);
                    unlocked++;
                } catch (Throwable t) {
                    MyMod.LOG.debug("Could not complete the Thaumcraft research " + key + " for " + name, t);
                }
            }
        }
        if (unlocked > 0) {
            MyMod.LOG.info("Nascent White Branch: unlocked {} Thaumcraft researches for {}", unlocked, name);
        }
    }

    /** Teleports a wearer who fell out of the world back onto the surface. */
    private static void rescueFromTheVoid(EntityPlayer player) {
        if (player.posY >= VOID_RESCUE_Y) return;
        int x = MathHelper.floor_double(player.posX);
        int z = MathHelper.floor_double(player.posZ);
        int y = player.worldObj.getTopSolidOrLiquidBlock(x, z);
        if (y <= 0) {
            // A void world has no surface to come back to, so the world's spawn point is the next best thing.
            ChunkCoordinates spawn = player.worldObj.getSpawnPoint();
            x = spawn.posX;
            z = spawn.posZ;
            y = Math.max(spawn.posY, 1);
        }
        player.setPositionAndUpdate(x + 0.5D, y + 1.0D, z + 0.5D);
        player.fallDistance = 0.0F;
        player.motionY = 0.0D;
        MyMod.LOG.info("Nascent White Branch: pulled {} back out of the void", player.getCommandSenderName());
    }
}
