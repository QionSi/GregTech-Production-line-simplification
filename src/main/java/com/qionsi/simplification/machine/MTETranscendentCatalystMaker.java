package com.qionsi.simplification.machine;

import static com.gtnewhorizon.structurelib.structure.StructureUtility.lazy;
import static com.gtnewhorizon.structurelib.structure.StructureUtility.ofBlock;
import static com.gtnewhorizon.structurelib.structure.StructureUtility.onElementPass;
import static gregtech.api.enums.HatchElement.InputBus;
import static gregtech.api.enums.HatchElement.InputHatch;
import static gregtech.api.enums.HatchElement.Maintenance;
import static gregtech.api.enums.HatchElement.OutputBus;
import static gregtech.api.enums.HatchElement.OutputHatch;
import static gregtech.api.enums.Textures.BlockIcons.OVERLAY_DTPF_OFF;
import static gregtech.api.enums.Textures.BlockIcons.OVERLAY_DTPF_ON;
import static gregtech.api.enums.Textures.BlockIcons.OVERLAY_FUSION1_GLOW;
import static gregtech.api.util.GTStructureUtility.buildHatchAdder;
import static gregtech.api.util.GTStructureUtility.ofFrame;
import static gregtech.common.misc.WirelessNetworkManager.addEUToGlobalEnergyMap;
import static gregtech.common.misc.WirelessNetworkManager.getUserEU;
import static gregtech.common.misc.WirelessNetworkManager.processInitialSettings;

import java.math.BigInteger;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import javax.annotation.Nonnull;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.StatCollector;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.fluids.FluidStack;

import com.dreammaster.block.BlockList;
import com.gtnewhorizon.structurelib.alignment.constructable.ISurvivalConstructable;
import com.gtnewhorizon.structurelib.structure.IStructureDefinition;
import com.gtnewhorizon.structurelib.structure.IStructureElement;
import com.gtnewhorizon.structurelib.structure.ISurvivalBuildEnvironment;
import com.gtnewhorizon.structurelib.structure.StructureDefinition;
import com.gtnewhorizon.structurelib.structure.StructureUtility;
import com.qionsi.simplification.MyMod;
import com.qionsi.simplification.recipe.ModRecipeMaps;
import com.qionsi.simplification.recipe.TranscendentCatalystRecipes;

import gregtech.api.casing.Casings;
import gregtech.api.enums.Materials;
import gregtech.api.enums.VoidingMode;
import gregtech.api.interfaces.ITexture;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.logic.ProcessingLogic;
import gregtech.api.metatileentity.implementations.MTEExtendedPowerMultiBlockBase;
import gregtech.api.metatileentity.implementations.MTEHatchInput;
import gregtech.api.recipe.RecipeMap;
import gregtech.api.recipe.check.CheckRecipeResult;
import gregtech.api.recipe.check.CheckRecipeResultRegistry;
import gregtech.api.render.TextureFactory;
import gregtech.api.structure.error.StructureError;
import gregtech.api.util.GTRecipe;
import gregtech.api.util.GTUtility;
import gregtech.api.util.MultiblockTooltipBuilder;
import gregtech.api.util.OverclockCalculator;

/**
 * 超维度催化剂制造机 / Transcendent Catalyst Maker.
 * <p>
 * Heats dusts and gases with superconducting coils until they turn into one of the five dimensionally transcendent
 * catalysts. The shape lives in the blueprint
 * {@code assets/simplification/multiblock/transcendent_catalyst_maker.mb}, which {@link StructureBlueprintFile} reads
 * at
 * runtime.
 *
 * <h2>What is special about it</h2>
 *
 * <ul>
 * <li>It takes its power straight out of the player's wireless network, exactly as GregTech's own Transcendent Plasma
 * Mixer ({@code MTETranscendentPlasmaMixer}) does: no energy hatch is needed, none is accepted, and the whole run is
 * paid for in one go when the recipe starts. A run whose cost the balance cannot cover does not start.</li>
 * <li>The number of parallels is typed into the machine's power panel rather than derived from the hatches: any whole
 * number from {@value #MIN_PARALLEL} to {@value #MAX_PARALLEL}, {@value #MIN_PARALLEL} until the player says otherwise,
 * and kept with the machine.</li>
 * <li>Recipe voltage is never capped by the tier of the energy hatch.</li>
 * <li>Hatches are kept apart by role: the recipe fluids go in on the dimensional injection casings, everything that
 * comes out and the item buses go on the transcendent casings, the maintenance hatch sits on an injection casing, and
 * the dimensional bridges are reserved for the coolants (which are not part of any recipe).</li>
 * </ul>
 */
public class MTETranscendentCatalystMaker extends MTEExtendedPowerMultiBlockBase<MTETranscendentCatalystMaker>
    implements ISurvivalConstructable {

    private static final String STRUCTURE_PIECE_MAIN = "main";

    /** The blueprint this machine is built from. */
    private static final String STRUCTURE_FILE_PATH = MyMod.MODID + ":multiblock/transcendent_catalyst_maker";

    /**
     * The shape, read from the blueprint: one line per level with the top level first and one comma separated cell per
     * depth position with the one nearest the player first. See {@link StructureBlueprintFile} for the exact format.
     */
    private static final String[][] shape = StructureBlueprintFile.read(STRUCTURE_FILE_PATH);

    /** Where the {@code ~} of the blueprint sits, which is where the controller goes. */
    private static final int HORIZONTAL_OFF_SET = 6;
    private static final int VERTICAL_OFF_SET = 6;
    private static final int DEPTH_OFF_SET = 0;

    /** 超维度机械方块 the shell has to keep; the rest may be a hatch instead. */
    public static final int MIN_TRANSCENDENT_CASINGS = 11;

    /** 维度注入机械方块 the shell has to keep. */
    public static final int MIN_INJECTION_CASINGS = 5;

    /**
     * The parallel count the player can set: one to {@value #MAX_PARALLEL} (33,554,432 = 2^25). {@value #MIN_PARALLEL}
     * is the default and the floor, and a count that came out of a save outside the range is brought back into it, so
     * the effective count can never be zero or negative.
     */
    public static final int MIN_PARALLEL = 1;
    public static final int MAX_PARALLEL = 33_554_432;

    /**
     * Marks how a save stores the parallel count. Version 2 is the power panel's own text box
     * ({@code powerPanelMaxParallel}) plus the {@code alwaysMaxParallel} flag; version 1 and earlier stored the count
     * in the machine mode. The marker is what lets a save written before the rework be recognised and started over at
     * {@value #MIN_PARALLEL} instead of being read as "use the maximum".
     */
    private static final String NBT_PARALLEL_VERSION = "simplificationParallelVersion";
    private static final int PARALLEL_VERSION = 2;

    /** Number of lines the tooltip takes from the language file; missing ones are skipped. */
    private static final int TOOLTIP_LINES = 24;

    private static IStructureDefinition<MTETranscendentCatalystMaker> DEFINITION;

    private static final ITexture CASING = Casings.DimensionallyTranscendentCasing.getCasingTexture();
    private static final ITexture OVERLAY_ACTIVE = TextureFactory.builder()
        .addIcon(OVERLAY_DTPF_ON)
        .extFacing()
        .build();
    private static final ITexture OVERLAY_ACTIVE_GLOW = TextureFactory.builder()
        .addIcon(OVERLAY_FUSION1_GLOW)
        .extFacing()
        .glow()
        .build();
    private static final ITexture OVERLAY_IDLE = TextureFactory.builder()
        .addIcon(OVERLAY_DTPF_OFF)
        .extFacing()
        .build();

    /** How many transcendent casings the last structure check found. */
    private int transcendentCasings;
    /** How many dimensional injection casings the last structure check found. */
    private int injectionCasings;

    /**
     * The player whose wireless network pays for the runs, worked out on the machine's first tick after it is placed
     * or loaded, exactly as {@code MTETranscendentPlasmaMixer} does it. GTNH books the network by player UUID (or, in
     * a team, by the team leader's).
     */
    private UUID ownerUUID;

    /**
     * The energy the last run was charged to the wireless network, negative because it was taken away, or zero when
     * nothing has been charged. Kept the way the mixer keeps it, on the machine rather than in the recipe logic, so it
     * survives from one recipe check to the next.
     */
    private BigInteger finalConsumption = BigInteger.ZERO;

    /** Parallels the current run actually calculated, used to charge the coolant for what really ran. */
    private int lastRunParallels = 1;

    public MTETranscendentCatalystMaker(int aID, String aName, String aNameRegional) {
        super(aID, aName, aNameRegional);
        startAtOneParallel();
    }

    public MTETranscendentCatalystMaker(String aName) {
        super(aName);
        startAtOneParallel();
    }

    /**
     * Sets the machine up so that its parallel count is the player's own number, starting at {@value #MIN_PARALLEL}.
     * <p>
     * GregTech's power panel has two halves: a text box holding {@code powerPanelMaxParallel}, which is what the player
     * types, and a "always use the maximum" checkbox holding {@code alwaysMaxParallel}, which makes the machine ignore
     * the box and run at {@link #getMaxParallelRecipes()} - here {@value #MAX_PARALLEL} recipes. The checkbox is off
     * and
     * the box is at one when a machine is first placed, so a freshly built machine runs one recipe at a time until its
     * owner says otherwise.
     */
    private void startAtOneParallel() {
        alwaysMaxParallel = false;
        powerPanelMaxParallel = MIN_PARALLEL;
    }

    @Override
    public void saveNBTData(NBTTagCompound aNBT) {
        super.saveNBTData(aNBT);
        aNBT.setInteger(NBT_PARALLEL_VERSION, PARALLEL_VERSION);
    }

    /**
     * Reads the parallel count back, and repairs the two ways a save can disagree with the current machine.
     * <p>
     * A save written before the parallel rework has no version marker: it kept the count as a machine mode of 0..6 and
     * left {@code alwaysMaxParallel} at GregTech's default of {@code true}, which against today's maximum would mean
     * "run {@value #MAX_PARALLEL} recipes at a time". Such a save is started over at {@value #MIN_PARALLEL}. A save
     * that does have the marker keeps its number, but never outside {@value #MIN_PARALLEL} to {@value #MAX_PARALLEL}:
     * {@code getTrueParallel()} floors the result at one anyway, and the coolant a run burns is multiplied by this
     * number, so a stored zero or a negative one is not something to pass on.
     */
    @Override
    public void loadNBTData(NBTTagCompound aNBT) {
        super.loadNBTData(aNBT);
        if (aNBT.getInteger(NBT_PARALLEL_VERSION) < PARALLEL_VERSION) {
            MyMod.LOG.info(
                "Transcendent Catalyst Maker: this machine was saved before the parallel count became a typed-in "
                    + "number (save version {}); its parallel count starts over at {}.",
                aNBT.getInteger(NBT_PARALLEL_VERSION),
                MIN_PARALLEL);
            startAtOneParallel();
        }
        if (powerPanelMaxParallel < MIN_PARALLEL || powerPanelMaxParallel > MAX_PARALLEL) {
            int clamped = GTUtility.clamp(powerPanelMaxParallel, MIN_PARALLEL, MAX_PARALLEL);
            MyMod.LOG.info(
                "Transcendent Catalyst Maker: the stored parallel count {} is outside the allowed range {} to {}; it "
                    + "is brought back to {}.",
                powerPanelMaxParallel,
                MIN_PARALLEL,
                MAX_PARALLEL,
                clamped);
            powerPanelMaxParallel = clamped;
        }
    }

    @Override
    public IMetaTileEntity newMetaEntity(IGregTechTileEntity aTileEntity) {
        return new MTETranscendentCatalystMaker(this.mName);
    }

    /**
     * Adds the owner to the wireless network on the machine's first tick, exactly as {@code MTETranscendentPlasmaMixer}
     * does, and remembers whose balance pays for the runs.
     */
    @Override
    public void onPreTick(IGregTechTileEntity aBaseMetaTileEntity, long aTick) {
        super.onPreTick(aBaseMetaTileEntity, aTick);
        if (aBaseMetaTileEntity.isServerSide() && (aTick == 1)) {
            ownerUUID = processInitialSettings(aBaseMetaTileEntity);
        }
    }

    /**
     * The wireless network account this machine spends from.
     * <p>
     * The mixer fills this in on the machine's first pre-tick; the fallback here only covers the window before that
     * first tick, so that a recipe check can never be handed a null player.
     */
    private UUID wirelessOwner() {
        if (ownerUUID == null) {
            ownerUUID = processInitialSettings(getBaseMetaTileEntity());
            MyMod.LOG.info(
                "Transcendent Catalyst Maker: taking power from the wireless network of {} - WirelessNetworkManager"
                    + ".processInitialSettings()/getUserEU()/addEUToGlobalEnergyMap(), no energy hatch.",
                ownerUUID);
        }
        return ownerUUID;
    }

    /**
     * Checks the blueprint against the machine's own offsets and writes what it asks for into the log. Safe to call at
     * registration; the definition itself is built later, on the first structure check.
     */
    public static void prepareStructure() {
        StructureBlueprintFile
            .verifyControllerPosition(STRUCTURE_FILE_PATH, shape, HORIZONTAL_OFF_SET, VERTICAL_OFF_SET, DEPTH_OFF_SET);
        MyMod.LOG.info(
            "Transcendent Catalyst Maker: the blueprint draws {} transcendent casings, {} injection casings, {} bridge "
                + "casings, {} black plutonium blocks, {} neutronium frames and {} superconducting coil blocks; the "
                + "shell has to keep {} and {} of the first two",
            StructureBlueprintFile.count(shape, 'B'),
            StructureBlueprintFile.count(shape, 'A'),
            StructureBlueprintFile.count(shape, 'C'),
            StructureBlueprintFile.count(shape, 'D'),
            StructureBlueprintFile.count(shape, 'E'),
            StructureBlueprintFile.count(shape, 'F'),
            MIN_TRANSCENDENT_CASINGS,
            MIN_INJECTION_CASINGS);
        MyMod.LOG.info(
            "Transcendent Catalyst Maker: parallel count is the number typed into the power panel - allowed range {} "
                + "to {} (getMaxParallelRecipes() returns {} as the ceiling, the player's own number is "
                + "powerPanelMaxParallel and getTrueParallel() is what the run uses) - it starts at {} and is stored "
                + "with the machine.",
            MIN_PARALLEL,
            MAX_PARALLEL,
            MAX_PARALLEL,
            MIN_PARALLEL);
        MyMod.LOG.info(
            "Transcendent Catalyst Maker: power comes from the player's wireless network and nowhere else, the same "
                + "way GregTech's MTETranscendentPlasmaMixer does it - the structure has no energy hatch at all. The "
                + "account is WirelessNetworkManager.processInitialSettings(), read on the machine's first tick ("
                + "WirelessNetworkManager.getUserEU()); a run is checked against that balance and then paid for in one "
                + "go with WirelessNetworkManager.addEUToGlobalEnergyMap() when the recipe starts, after which "
                + "ProcessingLogic.overwriteCalculatedEut(0) leaves nothing to drain per tick. A run the balance "
                + "cannot cover reports insufficientStartupPower instead of starting, and no energy hatch is needed.");
    }

    private static IStructureDefinition<MTETranscendentCatalystMaker> getDefinition() {
        if (DEFINITION == null) DEFINITION = buildDefinition();
        return DEFINITION;
    }

    private static IStructureDefinition<MTETranscendentCatalystMaker> buildDefinition() {
        try {
            return StructureDefinition.<MTETranscendentCatalystMaker>builder()
                .addShape(STRUCTURE_PIECE_MAIN, StructureUtility.transpose(shape))
                // 维度注入机械方块: the recipe fluids come in here, and so does the maintenance hatch.
                .addElement(
                    'A',
                    buildHatchAdder(MTETranscendentCatalystMaker.class).atLeast(InputHatch, Maintenance)
                        .casingIndex(Casings.DimensionalInjectionCasing.getTextureId())
                        .hint(1)
                        .buildAndChain(
                            onElementPass(x -> ++x.injectionCasings, Casings.DimensionalInjectionCasing.asElement())))
                // 超维度机械方块: everything that leaves the machine plus the item buses. Power comes from the
                // wireless network, so there is no energy hatch here - not even a wireless one.
                .addElement(
                    'B',
                    buildHatchAdder(MTETranscendentCatalystMaker.class).atLeast(InputBus, OutputBus, OutputHatch)
                        .casingIndex(Casings.DimensionallyTranscendentCasing.getTextureId())
                        .hint(2)
                        .buildAndChain(
                            onElementPass(
                                x -> ++x.transcendentCasings,
                                Casings.DimensionallyTranscendentCasing.asElement())))
                // 维度桥接方块: reserved for the coolants, which no recipe asks for.
                .addElement(
                    'C',
                    buildHatchAdder(MTETranscendentCatalystMaker.class).atLeast(InputHatch)
                        .casingIndex(Casings.DimensionalBridge.getTextureId())
                        .hint(3)
                        .buildAndChain(Casings.DimensionalBridge.asElement()))
                // 黑钚块 comes from New Horizons Core Mod, which only fills its block list during its own pre-init, so
                // it is resolved when the structure is first walked. Handing StructureLib a null block here used to
                // crash the NEI structure preview, so the fallback is a real block plus a loud log line.
                .addElement('D', lazy(t -> blackPlutoniumElement()))
                .addElement('E', ofFrame(Materials.Neutronium))
                .addElement('F', Casings.SuperconductingCoilBlock.asElement())
                .build();
        } catch (Throwable t) {
            MyMod.LOG.error(
                "Could not build the Transcendent Catalyst Maker structure definition; the machine falls back to a "
                    + "single block so the game keeps running.",
                t);
            return StructureDefinition.<MTETranscendentCatalystMaker>builder()
                .addShape(STRUCTURE_PIECE_MAIN, new String[][] { { "~" } })
                .build();
        }
    }

    /**
     * The structure element for the {@code D} positions: the black plutonium block of New Horizons Core Mod.
     * <p>
     * That mod keeps its blocks in the {@link BlockList} enum and only fills the entries in during its own pre-init, so
     * the lookup happens here, at the first walk of the structure, rather than while this class is being loaded. A null
     * block would make StructureLib throw while the NEI preview builds the machine - which is exactly what it used to
     * do - so a block that could not be resolved falls back to a real one and says so in the log.
     */
    private static IStructureElement<MTETranscendentCatalystMaker> blackPlutoniumElement() {
        ItemStack stack = null;
        try {
            stack = BlockList.BlackPlutonium.get();
        } catch (Throwable t) {
            MyMod.LOG.error("Could not read the black plutonium block out of New Horizons Core Mod", t);
        }
        if (stack == null || stack.getItem() == null) {
            MyMod.LOG.error(
                "The black plutonium block was not found; the D positions of the Transcendent Catalyst Maker accept "
                    + "iron blocks instead until that is fixed.");
            return ofBlock(Blocks.iron_block, 0);
        }
        Block block = Block.getBlockFromItem(stack.getItem());
        MyMod.LOG.info(
            "Transcendent Catalyst Maker: the D positions are bound to {} (metadata {})",
            stack.getDisplayName(),
            stack.getItemDamage());
        return ofBlock(block, stack.getItemDamage());
    }

    @Override
    public IStructureDefinition<MTETranscendentCatalystMaker> getStructureDefinition() {
        return getDefinition();
    }

    @Override
    public void checkMachine(IGregTechTileEntity aBaseMetaTileEntity, ItemStack aStack, List<StructureError> errors) {
        injectionCasings = 0;
        transcendentCasings = 0;
        if (!checkPiece(STRUCTURE_PIECE_MAIN, HORIZONTAL_OFF_SET, VERTICAL_OFF_SET, DEPTH_OFF_SET, errors)) return;
        checkCasingMin(errors, transcendentCasings, MIN_TRANSCENDENT_CASINGS);
        checkCasingMin(errors, injectionCasings, MIN_INJECTION_CASINGS);
        checkOneMaintenanceHatch(errors);
        checkHasAnyInput(errors);
        checkHasAnyOutput(errors);
    }

    @Override
    public void construct(ItemStack stackSize, boolean hintsOnly) {
        buildPiece(STRUCTURE_PIECE_MAIN, stackSize, hintsOnly, HORIZONTAL_OFF_SET, VERTICAL_OFF_SET, DEPTH_OFF_SET);
    }

    @Override
    public int survivalConstruct(ItemStack stackSize, int elementBudget, ISurvivalBuildEnvironment env) {
        if (mMachine) return -1;
        return survivalBuildPiece(
            STRUCTURE_PIECE_MAIN,
            stackSize,
            HORIZONTAL_OFF_SET,
            VERTICAL_OFF_SET,
            DEPTH_OFF_SET,
            elementBudget,
            env,
            false,
            true);
    }

    @Override
    public RecipeMap<?> getRecipeMap() {
        return ModRecipeMaps.transcendentCatalystRecipes;
    }

    /**
     * The most parallels this machine can ever run: {@value #MAX_PARALLEL}, i.e. 2^25.
     * <p>
     * GregTech calls this "the absolute maximum number of parallels possible right now" and uses it for two things:
     * {@code getTrueParallel()} caps the player's number with it, and the power panel's text box takes its upper bound
     * from it - {@code makeParallelConfiguratorTextFieldWidget} builds the box as {@code numbersInt(1,
     * getMaxParallelRecipes())}, and the legacy panel's validator clamps to the same pair. Returning the ceiling here
     * is therefore what makes the box accept any number from {@value #MIN_PARALLEL} to {@value #MAX_PARALLEL}; the
     * number the player actually typed lives in {@code powerPanelMaxParallel} and is what
     * {@link #getTrueParallel()} returns, and "always use the maximum" makes the machine use this ceiling itself.
     * It used to return {@code 1 << machineMode}, which is what held the count to the seven powers of two from 1 to 64
     * that the mode button could cycle through.
     */
    @Override
    public int getMaxParallelRecipes() {
        // The ceiling stays at MAX_PARALLEL so the power panel's text box can be edited: it is built as
        // numbersInt(1, getMaxParallelRecipes()). Clamping this by the coolant on hand (tried earlier) froze the box at
        // 1 whenever the hatches happened to be empty, and the player could not type a larger number at all.
        //
        // The coolant is instead accounted for at run time: validateRecipe() below lowers maxParallel to what the
        // coolant can pay for, so the coolant and the parallels it buys stay in agreement without touching this
        // ceiling.
        return MAX_PARALLEL;
    }

    /**
     * The recipe logic, with the power taken out of the wireless network the way GregTech's own
     * {@code MTETranscendentPlasmaMixer} takes it.
     * <p>
     * The mixer's three ingredients are copied here:
     * <ul>
     * <li>{@code validateRecipe} asks {@code WirelessNetworkManager.getUserEU(ownerUUID)} for the balance and refuses
     * the recipe with {@code insufficientStartupPower} when it cannot pay for the run, so the machine does not start
     * on an empty network;</li>
     * <li>{@code onRecipeStart} hands the whole cost of the run to
     * {@code WirelessNetworkManager.addEUToGlobalEnergyMap(ownerUUID, cost)}, which subtracts it and returns false
     * rather than going below zero, and then calls {@code ProcessingLogic.overwriteCalculatedEut(0)} so that the
     * machine draws nothing per tick from any hatch - there is none;</li>
     * <li>the overclock calculator is {@code OverclockCalculator.ofNoOverclock(recipe)}, so the recipe's own EU/t and
     * duration are the numbers that are used and paid for.</li>
     * </ul>
     * One difference from the mixer: its recipes carry an {@code EU_MULTIPLIER} metadata value (ten by default), which
     * is why it reads one; the catalyst recipes carry none and are written as "EU/t for a duration", so one parallel of
     * one run costs {@code mEUt * mDuration} EU, and nothing is multiplied by ten.
     * <p>
     * The parallel count the player typed - the same number {@link #checkProcessing()} measures the coolant against -
     * is
     * what the balance has to cover before a run may start. The mixer instead quietly runs fewer parallels when the
     * balance cannot cover them all; doing that here would make the coolant it burns disagree with the parallels it
     * actually runs, so the machine asks for the whole amount and simply does not start when the network is short.
     */
    @Override
    protected ProcessingLogic createProcessingLogic() {
        return new ProcessingLogic() {

            /** What one parallel of the run being looked at costs in total. */
            private BigInteger parallelCost = BigInteger.ZERO;

            @Override
            protected @Nonnull CheckRecipeResult validateRecipe(@Nonnull GTRecipe recipe) {
                // One parallel of the whole run, up front: EU/t times the number of ticks it lasts. BigInteger
                // because the stellar catalyst costs 2,147,483,647 EU/t for 100 ticks even at a single parallel, and
                // the parallel count can take that to 33,554,432 times as much.
                parallelCost = BigInteger.valueOf(recipe.mEUt)
                    .multiply(BigInteger.valueOf(recipe.mDuration));

                // Clamp the parallel count to what the coolant on hand can pay for. The coolant a run burns scales with
                // the parallel count, so a player who typed a large number used to get NO_RECIPE - which the GUI shows
                // as "no recipe detected" and sends them looking for a missing recipe instead of a missing coolant.
                // Lowering maxParallel keeps the coolant and the parallels it buys in agreement.
                TranscendentCatalystRecipes.Coolant coolant = coolantOnHand();
                if (coolant != null && coolant.amount > 0) {
                    long affordable = countCoolant(coolant.fluid) / coolant.amount;
                    if (affordable < maxParallel) maxParallel = (int) Math.max(1, affordable);
                }

                BigInteger wantedEU = parallelCost.multiply(BigInteger.valueOf(Math.max(1, maxParallel)));
                BigInteger availableEU = getUserEU(wirelessOwner());
                if (availableEU.compareTo(wantedEU) < 0) {
                    finalConsumption = BigInteger.ZERO;
                    return CheckRecipeResultRegistry.insufficientStartupPower(wantedEU);
                }
                return CheckRecipeResultRegistry.SUCCESSFUL;
            }

            @Override
            protected @Nonnull CheckRecipeResult onRecipeStart(@Nonnull GTRecipe recipe) {
                // Remember the actual parallel count of this run. The helper can lower it below maxParallel when the
                // inputs or the output space do not allow that many, and the coolant must only be charged for the
                // parallels that actually run.
                lastRunParallels = Math.max(1, calculatedParallels);
                finalConsumption = parallelCost.multiply(BigInteger.valueOf(-calculatedParallels));
                // Energy is taken out of the wireless network all at once, as the mixer does it. If the balance has
                // dropped below what the run costs between the check above and this call, the run is refused and the
                // inputs it has already consumed are voided - the mixer documents the same behaviour.
                if (!addEUToGlobalEnergyMap(wirelessOwner(), finalConsumption)) {
                    return CheckRecipeResultRegistry.insufficientStartupPower(finalConsumption);
                }
                // The run is paid for, so the machine must not draw anything per tick: with the calculated EU/t at
                // zero, MTEExtendedPowerMultiBlockBase.onRunningTick has nothing to drain and never stops the machine
                // for power loss.
                overwriteCalculatedEut(0);
                return CheckRecipeResultRegistry.SUCCESSFUL;
            }

            @Override
            protected @Nonnull OverclockCalculator createOverclockCalculator(@Nonnull GTRecipe recipe) {
                return OverclockCalculator.ofNoOverclock(recipe);
            }
        }.setMaxParallelSupplier(this::getTrueParallel);
    }

    /**
     * The voltage is only used to find the recipe, exactly as in the mixer: the machine has no energy hatch to take a
     * tier from, and {@code setUnlimitedTierSkips()} is what keeps a recipe of any tier findable.
     */
    @Override
    protected void setProcessingLogicPower(ProcessingLogic logic) {
        logic.setAvailableVoltage(Long.MAX_VALUE);
        logic.setAvailableAmperage(1);
        logic.setAmperageOC(false);
        logic.setUnlimitedTierSkips();
    }

    /**
     * Runs the recipe, but only after one of the coolants has been picked at random and found to be available.
     * <p>
     * The coolants are not part of any recipe: the machine burns one of the four per run, and which one is decided when
     * the run starts. It is consumed from the input hatches on the dimensional bridges. If it is not there in the
     * amount
     * the recipe needs, the run does not start at all and the recipe's own inputs are left alone.
     */
    @Override
    public CheckRecipeResult checkProcessing() {
        TranscendentCatalystRecipes.Coolant coolant = coolantOnHand();
        if (coolant == null) return super.checkProcessing();

        // The coolant a run burns grows with the parallel count, and that count can go up to MAX_PARALLEL, so the
        // product is worked out as a long: 100,000 x 33,554,432 = 3.36e12 does not fit in an int, and an overflowed
        // requirement would come out negative and pass every "is there enough?" test.
        // Measured against what the coolant can actually pay for, not against the number in the power panel: the
        // parallel count may already have been lowered by validateRecipe().
        long affordableParallels = Math.max(1, countCoolant(coolant.fluid) / Math.max(1, coolant.amount));
        long wantedAmount = (long) coolant.amount * Math.min(Math.max(1, getTrueParallel()), affordableParallels);
        if (!hasCoolant(coolant.fluid, wantedAmount)) {
            // Diagnostic on purpose: NO_RECIPE is the only thing the GUI gets to show, so without this line "no recipe
            // detected" gives no way to tell a coolant shortage from anything else. Printed at most once per coolant.
            if (noRecipeReports.add("coolant:" + coolant.name)) {
                MyMod.LOG.debug(
                    "Transcendent Catalyst Maker: coolant check failed for {} - hatches hold {} mB, the run wants {} mB "
                        + "(parallels {}). The run is refused with NO_RECIPE, which the GUI shows as \"no recipe\".",
                    coolant.name,
                    countCoolant(coolant.fluid),
                    wantedAmount,
                    getTrueParallel());
                MyMod.LOG.debug(
                    "Transcendent Catalyst Maker: looking for {} ({}), the input hatches actually hold {}",
                    coolant.fluid.getLocalizedName(),
                    coolant.fluid.getUnlocalizedName(),
                    describeInputHatches());
            }
            return CheckRecipeResultRegistry.NO_RECIPE;
        }

        CheckRecipeResult result = super.checkProcessing();
        if (!result.wasSuccessful()) {
            // Says explicitly that the coolant was fine and the generic recipe lookup is what failed, which separates
            // "missing ingredient / matching failure" from "coolant shortage" in the log.
            if (noRecipeReports.add("lookup")) {
                MyMod.LOG.debug(
                    "Transcendent Catalyst Maker: the coolant was fine but the recipe lookup failed with {}. Check the "
                        + "circuit number, the item/fluid inputs, and that a matching recipe exists.",
                    result);
            }
            return result;
        }
        if (result.wasSuccessful()) {
            // A single FluidStack cannot hold more millibuckets than an int, so a requirement larger than that is
            // drained up to the int limit. hasCoolant() above has already established that at least this much is
            // there, so nothing is taken that is not owed.
            FluidStack wanted = coolant.fluid.copy();
            // Use the parallels the run actually calculated, not the requested ones: ParallelHelper can lower them
            // when inputs run out or the output is protected, and charging for the requested count over-consumes.
            long actualAmount = (long) coolant.amount * Math.max(1, lastRunParallels);
            wanted.amount = (int) Math.min(actualAmount, (long) Integer.MAX_VALUE);
            depleteInput(wanted);
        }
        return result;
    }

    /**
     * The coolant a run will actually burn: the first one the input hatches hold.
     * <p>
     * This used to be {@code TranscendentCatalystRecipes.pickCoolant()}, which picks one at random out of the four. Two
     * things went wrong with that. A player who stocked only one coolant still lost the roll three times out of four,
     * so the machine reported no recipe. And because {@code pickCoolant()} was called separately from
     * {@code validateRecipe}, {@code checkProcessing} and {@code onRecipeStart}, the three could disagree and the run
     * was
     * validated against one fluid and charged for another.
     * <p>
     * Falling back to the random pick only when the hatches hold none of them keeps the "which coolant is missing"
     * message pointing at a real fluid.
     */
    private TranscendentCatalystRecipes.Coolant coolantOnHand() {
        TranscendentCatalystRecipes.Coolant best = null;
        long bestAmount = 0;
        for (TranscendentCatalystRecipes.Coolant candidate : TranscendentCatalystRecipes.coolants()) {
            long amount = countCoolant(candidate.fluid);
            if (amount > bestAmount) {
                best = candidate;
                bestAmount = amount;
            }
        }
        return best != null ? best : TranscendentCatalystRecipes.pickCoolant();
    }

    /** Reasons already reported, so the once-a-tick diagnostics do not flood the log. */
    private static final java.util.Set<String> noRecipeReports = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * What the input hatches hold, for the "no recipe" diagnostic.
     * <p>
     * Without this the log could only say "the hatches hold 0 mB", which does not distinguish "the player put the wrong
     * fluid in" from "the player put it in the wrong hatch". Listing the actual contents answers that in one line.
     */
    private String describeInputHatches() {
        if (mInputHatches.isEmpty()) return "no input hatches at all";
        StringBuilder text = new StringBuilder();
        for (MTEHatchInput hatch : mInputHatches) {
            java.util.List<FluidStack> contents = fluidsIn(hatch);
            if (text.length() > 0) text.append("; ");
            if (contents.isEmpty()) {
                text.append("empty");
            } else {
                for (int i = 0; i < contents.size(); i++) {
                    FluidStack stack = contents.get(i);
                    if (i > 0) text.append(" + ");
                    text.append(
                        stack.getLocalizedName() + " (" + stack.getUnlocalizedName() + ") " + stack.amount + " mB");
                }
            }
        }
        return text.toString();
    }

    /**
     * Every fluid stack the given hatch holds, read through {@code IFluidHandler}.
     * <p>
     * {@code getFluid()} was used here and returned null for hatches that were visibly full - it only reports one slot
     * and does not go through the {@code IFluidHandler} view that a multi tank hatch exposes. Walking the tanks of
     * {@code getFluidInTank} is the interface GregTech's own code drains through, so it sees what the GUI sees.
     */
    private static java.util.List<FluidStack> fluidsIn(MTEHatchInput hatch) {
        java.util.List<FluidStack> found = new java.util.ArrayList<>(1);
        // 1.7.10 has no getFluidInTank(); IFluidHandler is queried through getTankInfo.
        try {
            net.minecraftforge.fluids.FluidTankInfo[] tanks = hatch
                .getTankInfo(net.minecraftforge.common.util.ForgeDirection.UNKNOWN);
            if (tanks != null) {
                for (net.minecraftforge.fluids.FluidTankInfo tank : tanks) {
                    if (tank != null && tank.fluid != null) found.add(tank.fluid);
                }
            }
        } catch (Throwable ignored) {
            // fall through to getFluid()
        }
        if (found.isEmpty()) {
            FluidStack legacy = hatch.getFluid();
            if (legacy != null) found.add(legacy);
        }
        return found;
    }

    /** How much of the coolant the input hatches hold between them. */
    private long countCoolant(FluidStack fluid) {
        long found = 0;
        if (fluid == null) return 0;
        for (MTEHatchInput hatch : mInputHatches) {
            for (FluidStack inHatch : fluidsIn(hatch)) {
                if (GTUtility.areFluidsEqual(inHatch, fluid)) found += inHatch.amount;
            }
        }
        return found;
    }

    private boolean hasCoolant(FluidStack fluid, long wantedAmount) {
        return countCoolant(fluid) >= wantedAmount;
    }

    @Override
    public String[] getStructureDescription(ItemStack stackSize) {
        return new String[] {
            "\u00a7e\u8d85\u7ef4\u5ea6\u50ac\u5316\u5242\u5236\u9020\u673a\u00a7r / Transcendent Catalyst Maker",
            "\u00a77The controller goes in the middle of the front wall. The shape is "
                + StructureBlueprintFile.width(shape)
                + " wide x "
                + StructureBlueprintFile.height(shape)
                + " tall x "
                + StructureBlueprintFile.depth(shape)
                + " deep.",
            "\u00a77A = Dimensional Injection Casing: recipe fluid inputs and the maintenance hatch.",
            "\u00a77B = Dimensionally Transcendent Casing: item buses and outputs. There is no energy hatch: the "
                + "machine takes its power from the wireless network.",
            "\u00a77C = Dimensional Bridge: the coolant inputs.",
            "\u00a77D = black plutonium block, E = neutronium frame, F = superconducting coil block." };
    }

    /**
     * The machine has no machine modes: its one setting, the parallel count, is a number the player types into the
     * power panel rather than a mode the mode button cycles through. GregTech draws the power panel button, and the
     * text box inside it, for every multiblock - {@code supportsPowerPanel()} is already {@code true} by default - so
     * nothing has to be added to the GUI here.
     */

    /**
     * Void protection, the button in the machine's GUI that switches what happens to an output which does not fit.
     * <p>
     * GregTech draws that button for every multiblock ({@code MTEMultiBlockBaseGui.createVoidExcessButton}), but it is
     * {@code supportsVoidProtection()} that decides whether the button does anything: with {@code false} the button is
     * drawn grayed out with the "forbidden" tooltip and a click is ignored. This machine used to leave it at GregTech's
     * default of {@code false}, which also made its starting voiding mode {@code VOID_ALL} - everything that did not
     * fit was destroyed and the player had no say in it. Returning {@code true} is what puts the item and fluid voiding
     * into the player's hands instead.
     * <p>
     * Nothing here is hard-wired to protect or to void. The click cycles through {@link #getAllowedVoidingModes()},
     * left click forwards and right click backwards, and the mode that comes out is what {@code protectsExcessItem()}
     * and {@code protectsExcessFluid()} report to the recipe logic. GregTech saves the mode in the machine's NBT
     * itself, so the choice survives the save.
     */
    @Override
    public boolean supportsVoidProtection() {
        return true;
    }

    /**
     * All four of GregTech's voiding modes are offered, so both kinds of output can be switched separately:
     * {@code VOID_NONE} protects items and fluids, {@code VOID_ITEM} voids only the excess items, {@code VOID_FLUID}
     * only the excess fluids and {@code VOID_ALL} voids both. Both kinds of output exist here - the recipes yield
     * catalysts as items and excited catalyst fluids - and an existing save that already had a mode stored keeps it as
     * long as the set is not narrowed.
     */
    @Override
    public Set<VoidingMode> getAllowedVoidingModes() {
        return VoidingMode.ALL_OPTIONS;
    }

    /**
     * The mode a freshly built machine starts in: {@link VoidingMode#VOID_NONE}, which protects both the item and the
     * fluid output. That is GregTech's own starting point for every multiblock that supports void protection, and it is
     * the safe one - an untouched machine never silently destroys an output. It is only a starting value, not a rule:
     * the player can move it to any of the four modes from the GUI. A machine that already exists keeps whatever mode
     * its save holds, {@code VOID_ALL} included, because the mode is read back from the NBT before this default is ever
     * consulted.
     */
    @Override
    public VoidingMode getDefaultVoidingMode() {
        return VoidingMode.VOID_NONE;
    }

    /**
     * Input separation, the button GregTech draws next to the power panel. The machine offers it and leaves the choice
     * to the player: it starts switched off, because these recipes take their solids from several buses at once.
     */
    @Override
    public boolean supportsInputSeparation() {
        return true;
    }

    @Override
    public boolean getDefaultInputSeparationMode() {
        return false;
    }

    /** Shorthand for a tooltip language key. */
    private static String lang(String suffix) {
        return StatCollector.translateToLocal("simplification.tooltip.transcendentCatalystMaker.tip." + suffix);
    }

    @Override
    protected MultiblockTooltipBuilder createTooltip() {
        final MultiblockTooltipBuilder tt = new MultiblockTooltipBuilder();
        tt.addMachineType("Transcendent Catalyst Maker");
        for (int line = 1; line <= TOOLTIP_LINES; line++) {
            String key = "simplification.tooltip.transcendentCatalystMaker." + line;
            if (StatCollector.canTranslate(key)) tt.addInfo(StatCollector.translateToLocal(key));
        }
        // The range is printed straight from this machine's own constants, so the tooltip can never drift away from
        // what the power panel actually allows.
        tt.addInfo(
            "Parallels are typed into the power panel: " + MIN_PARALLEL
                + " to "
                + MAX_PARALLEL
                + ", starting at "
                + MIN_PARALLEL
                + ".");
        // beginStructureBlock takes width, height and depth in that order, all three read off the blueprint so that an
        // edit to the structure keeps the tooltip correct.
        tt.addInfo(lang("credits"));
        tt.beginStructureBlock(
            StructureBlueprintFile.width(shape),
            StructureBlueprintFile.height(shape),
            StructureBlueprintFile.depth(shape),
            true)
            .addController(lang("controllerWhere") + (VERTICAL_OFF_SET + 1) + lang("levelSuffix"))
            .addCasing(MIN_TRANSCENDENT_CASINGS + "+", lang("casing"), false)
            .addCasing(MIN_INJECTION_CASINGS + "+", lang("injectionCasing"), false)
            .addMaintenanceHatch("1", lang("anyInjection"), 1)
            .addInputHatch("1+", lang("recipeFluids"), 1)
            .addInputHatch("1+", lang("coolants"), 3)
            .addOutputHatch("1+", lang("anyCasing"), 2)
            .addInputBus("1+", lang("anyCasing"), 2)
            .addOutputBus("1+", lang("anyCasing"), 2)
            .addOtherStructurePart(lang("bridgeName"), lang("bridgeWhere"))
            .addOtherStructurePart(lang("coilName"), lang("coilWhere"))
            .toolTipFinisher();
        return tt;
    }

    // The unused parameters are part of the interface.
    @Override
    public ITexture[] getTexture(IGregTechTileEntity baseMetaTileEntity, ForgeDirection side, ForgeDirection facing,
        int colorIndex, boolean active, boolean redstoneLevel) {
        if (side != facing) return new ITexture[] { CASING };
        return active ? new ITexture[] { CASING, OVERLAY_ACTIVE, OVERLAY_ACTIVE_GLOW }
            : new ITexture[] { CASING, OVERLAY_IDLE };
    }
}
