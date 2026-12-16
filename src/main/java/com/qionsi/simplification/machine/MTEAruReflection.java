package com.qionsi.simplification.machine;

import static com.gtnewhorizon.structurelib.structure.StructureUtility.ofBlock;
import static com.gtnewhorizon.structurelib.structure.StructureUtility.onElementPass;
import static gregtech.api.enums.HatchElement.Energy;
import static gregtech.api.enums.HatchElement.ExoticEnergy;
import static gregtech.api.enums.HatchElement.Maintenance;
import static gregtech.api.enums.Textures.BlockIcons.OVERLAY_FRONT_RESEARCH_COMPLETER;
import static gregtech.api.enums.Textures.BlockIcons.OVERLAY_FRONT_RESEARCH_COMPLETER_ACTIVE;
import static gregtech.api.enums.Textures.BlockIcons.OVERLAY_FRONT_RESEARCH_COMPLETER_ACTIVE_GLOW;
import static gregtech.api.enums.Textures.BlockIcons.OVERLAY_FRONT_RESEARCH_COMPLETER_GLOW;
import static gregtech.api.util.GTStructureUtility.buildHatchAdder;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.StatCollector;
import net.minecraftforge.common.util.ForgeDirection;

import com.gtnewhorizon.structurelib.alignment.constructable.ISurvivalConstructable;
import com.gtnewhorizon.structurelib.structure.IStructureDefinition;
import com.gtnewhorizon.structurelib.structure.ISurvivalBuildEnvironment;
import com.gtnewhorizon.structurelib.structure.StructureDefinition;
import com.gtnewhorizon.structurelib.structure.StructureUtility;
import com.qionsi.simplification.MyMod;
import com.qionsi.simplification.block.ModBlocks;

import gregtech.api.enums.Textures;
import gregtech.api.interfaces.ITexture;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.ICasingTextureProvider;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEExtendedPowerMultiBlockBase;
import gregtech.api.recipe.check.CheckRecipeResult;
import gregtech.api.recipe.check.CheckRecipeResultRegistry;
import gregtech.api.render.TextureFactory;
import gregtech.api.structure.error.StructureError;
import gregtech.api.util.MultiblockTooltipBuilder;
import tectech.mechanics.dataTransport.QuantumDataPacket;
import tectech.thing.metaTileEntity.hatch.MTEHatchDataOutput;

/**
 * 阿如的倒影 / Reflection of Aru.
 * <p>
 * The design document's premise: Aru was the virtual paradise the Red King built for the Golden Dreamland. It never
 * opened, was soaked through by forbidden knowledge, and stood as a tomb for thousands of years; when the World Tree
 * was corrupted, the Lord of Wisdom found Aru shared its technology, rewrote it, and put it in the Tree's place as the
 * vessel for the world's data and memory. What is left of the paradise threads still runs underneath, but the promise
 * of the far shore has become the centre of this one.
 * <p>
 * Mechanically it is a computation generator in the style of the Quantum Computer: it burns EU and yields one unit of
 * computation per {@value #EU_PER_COMPUTATION} EU.
 *
 * <h2>The structure</h2>
 *
 * The shape is the 111 x 110 x 113 scan of the Aru structure. Its single emerald block becomes the controller, and
 * every smooth quartz position accepts the maintenance, energy/exotic-energy and computation output hatches.
 * <p>
 * Air is written as a space, which StructureLib does not check at all, so only the non-air positions have to be
 * filled.
 */
public class MTEAruReflection extends MTEExtendedPowerMultiBlockBase<MTEAruReflection>
    implements ISurvivalConstructable, ICasingTextureProvider {

    /** Structure piece name. */
    public static final String STRUCTURE_PIECE_MAIN = "main";

    private static final String STRUCTURE_FILE_PATH = MyMod.MODID + ":multiblock/aru_reflection";

    private static final String[][] shape = StructureBlueprintFile.read(STRUCTURE_FILE_PATH);

    /** Where the {@code ~} sits inside the shape, in the A/B/C order: across, up, deep. */
    public static final int HORIZONTAL_OFF_SET = 55;
    public static final int VERTICAL_OFF_SET = 106;
    public static final int DEPTH_OFF_SET = 5;

    /** The design document asks for at least this many smooth quartz blocks in the shell. */
    public static final int MIN_SMOOTH_QUARTZ = 200;

    /** EU per unit of computation, as the design document states. */
    public static final int EU_PER_COMPUTATION = 100;

    /**
     * Ceiling on the computation this machine holds: {@code Integer.MAX_VALUE}.
     * <p>
     * Computation travels out as a {@code QuantumDataPacket}, whose payload the Research Station reads as a plain
     * {@code long} but which the research recipe's total is an {@code int} of. Capping here keeps the two from ever
     * disagreeing, and it stops a long-running machine from accumulating a number that no longer fits the recipe
     * system.
     */
    public static final long MAX_COMPUTATION = Integer.MAX_VALUE;

    /**
     * A free casing-texture page for the smooth quartz hatch positions. GT's own casings live on page 0, so a high page
     * keeps out of their way.
     */
    private static final int CASING_PAGE = 120;
    private static final int CASING_INDEX = CASING_PAGE * 128;

    private static IStructureDefinition<MTEAruReflection> DEFINITION;

    private int smoothQuartzCasings;

    /**
     * 光学发送接口 / optical transmission connectors, and the cloud computation server hatches that extend them.
     * Both carry computation out of the machine as {@link QuantumDataPacket}s.
     */
    public final List<MTEHatchDataOutput> mDataOutHatches = new ArrayList<>();

    /** Computation this machine has produced so far. */
    private long computation;

    /** EU not yet converted into a whole unit of computation. */
    private long computationRemainder;

    public MTEAruReflection(int aID, String aName, String aNameRegional) {
        super(aID, aName, aNameRegional);
    }

    public MTEAruReflection(String aName) {
        super(aName);
    }

    @Override
    public IMetaTileEntity newMetaEntity(IGregTechTileEntity aTileEntity) {
        return new MTEAruReflection(this.mName);
    }

    // ------------------------------------------------------------------ structure

    /** Reports the blueprint's size and verifies the controller marker against the machine offsets. */
    public static void prepareStructure() {
        StructureBlueprintFile
            .verifyControllerPosition(STRUCTURE_FILE_PATH, shape, HORIZONTAL_OFF_SET, VERTICAL_OFF_SET, DEPTH_OFF_SET);
        MyMod.LOG.info(
            "Aru's Reflection: structure blueprint is {} wide x {} tall x {} deep, controller at {}/{}/{} "
                + "(the emerald block position)",
            StructureBlueprintFile.width(shape),
            StructureBlueprintFile.height(shape),
            StructureBlueprintFile.depth(shape),
            HORIZONTAL_OFF_SET,
            VERTICAL_OFF_SET,
            DEPTH_OFF_SET);
    }

    /** Registers the smooth quartz casing texture on the page reserved for this machine's hatches. */
    private static int smoothQuartzCasingIndex() {
        if (Textures.BlockIcons.casingTexturePages[CASING_PAGE] == null) {
            Textures.BlockIcons.casingTexturePages[CASING_PAGE] = new ITexture[128];
        }
        if (Textures.BlockIcons.casingTexturePages[CASING_PAGE][0] == null && ModBlocks.aruStone != null) {
            Textures.BlockIcons.casingTexturePages[CASING_PAGE][0] = TextureFactory.of(ModBlocks.aruStone, 10);
        }
        return CASING_INDEX;
    }

    private static IStructureDefinition<MTEAruReflection> getDefinition() {
        if (DEFINITION == null) DEFINITION = buildDefinition();
        return DEFINITION;
    }

    private static IStructureDefinition<MTEAruReflection> buildDefinition() {
        try {
            return StructureDefinition.<MTEAruReflection>builder()
                .addShape(STRUCTURE_PIECE_MAIN, StructureUtility.transpose(shape))
                .addElement('A', ofBlock(Blocks.diamond_block, 0))
                .addElement('C', ofBlock(Blocks.gold_block, 0))
                .addElement('T', ofBlock(Blocks.stone, 0))
                .addElement('D', ofBlock(ModBlocks.aruSlabs[7], 0))
                .addElement('E', ofBlock(ModBlocks.aruSlabs[3], 0))
                .addElement('F', ofBlock(ModBlocks.aruSlabs[5], 0))
                .addElement('G', ofBlock(ModBlocks.aruStairs[6], 0))
                .addElement('H', ofBlock(ModBlocks.aruStairs[0], 0))
                .addElement('I', ofBlock(ModBlocks.aruStairs[3], 0))
                .addElement('J', ofBlock(ModBlocks.aruStone, 1))
                .addElement('K', ofBlock(ModBlocks.aruStone, 3))
                .addElement('L', ofBlock(ModBlocks.aruStone, 4))
                .addElement('M', ofBlock(ModBlocks.aruStone, 5))
                .addElement('N', ofBlock(ModBlocks.aruStone, 6))
                .addElement('O', ofBlock(ModBlocks.aruStone, 9))
                .addElement(
                    'P',
                    buildHatchAdder(MTEAruReflection.class)
                        .atLeast(Maintenance, Energy.or(ExoticEnergy), AruDataOutputHatchElement.INSTANCE)
                        .casingIndex(smoothQuartzCasingIndex())
                        .hint(1)
                        .buildAndChain(onElementPass(x -> ++x.smoothQuartzCasings, ofBlock(ModBlocks.aruStone, 10))))
                .addElement('Q', ofBlock(ModBlocks.aruStone, 11))
                .addElement('R', ofBlock(ModBlocks.aruStone, 12))
                .addElement('S', ofBlock(ModBlocks.aruWalls[3], 0))
                .build();
        } catch (Throwable t) {
            MyMod.LOG.error(
                "Could not build Aru's Reflection structure definition; falling back to a single block so the game "
                    + "keeps running.",
                t);
            return StructureDefinition.<MTEAruReflection>builder()
                .addShape(STRUCTURE_PIECE_MAIN, new String[][] { { "~" } })
                .build();
        }
    }

    @Override
    public IStructureDefinition<MTEAruReflection> getStructureDefinition() {
        return getDefinition();
    }

    @Override
    public void checkMachine(IGregTechTileEntity aBaseMetaTileEntity, ItemStack aStack, List<StructureError> errors) {
        smoothQuartzCasings = 0;
        if (!checkPiece(STRUCTURE_PIECE_MAIN, HORIZONTAL_OFF_SET, VERTICAL_OFF_SET, DEPTH_OFF_SET, errors)) return;
        checkCasingMin(errors, smoothQuartzCasings, MIN_SMOOTH_QUARTZ);
        checkOneMaintenanceHatch(errors);
        checkHasAnyEnergy(errors);
    }

    @Override
    public void clearHatches() {
        super.clearHatches();
        mDataOutHatches.clear();
        smoothQuartzCasings = 0;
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
    public String[] getStructureDescription(ItemStack stackSize) {
        return new String[] { "\u00a7e\u963f\u5982\u7684\u5012\u5f71\u00a7r / Reflection of Aru",
            "\u00a77The controller sits where the emerald block was: column " + (HORIZONTAL_OFF_SET + 1)
                + ", level "
                + (VERTICAL_OFF_SET + 1)
                + " from the top, depth "
                + (DEPTH_OFF_SET + 1)
                + ".",
            "\u00a77The shape is " + StructureBlueprintFile.width(shape)
                + " wide x "
                + StructureBlueprintFile.height(shape)
                + " tall x "
                + StructureBlueprintFile.depth(shape)
                + " deep.",
            "\u00a77Smooth quartz takes every hatch; at least " + MIN_SMOOTH_QUARTZ + " of them are in the shell.",
            "\u00a77Air in the original schematic is not required to be air.",
            "\u00a7eHint 1 dot: \u00a77Maintenance, energy / laser target and computation output hatches - any smooth quartz" };
    }

    /**
     * Takes a hatch into this machine's list if it is a data output hatch.
     * <p>
     * The hatch is also given this machine's casing texture, so it looks like the smooth quartz it replaced - the
     * design asks for the hatch texture to match the structure block.
     */
    public boolean addDataOutputToMachineList(IGregTechTileEntity aTileEntity, int aBaseCasingIndex) {
        if (aTileEntity == null) return false;
        IMetaTileEntity mte = aTileEntity.getMetaTileEntity();
        if (mte instanceof MTEHatchDataOutput) {
            ((gregtech.api.metatileentity.implementations.MTEHatch) mte).updateTexture(aBaseCasingIndex);
            return mDataOutHatches.add((MTEHatchDataOutput) mte);
        }
        return false;
    }

    // ------------------------------------------------------------------ computation

    /** EU per unit of computation, for the tooltip and any GUI that wants it. */
    public static int euPerComputation() {
        return EU_PER_COMPUTATION;
    }

    /** Computation this machine has produced so far. */
    public long getComputation() {
        return computation;
    }

    /**
     * Adds the computation an amount of spent EU buys.
     * <p>
     * The design document states the ratio plainly: {@value #EU_PER_COMPUTATION} EU per unit. Leftover EU is carried
     * to the next tick so the ratio stays exact. The running total is kept on the machine and saved with it, and is
     * capped at {@value #MAX_COMPUTATION}.
     */
    protected void produceComputation(long euSpent) {
        if (euSpent <= 0) return;
        long produced = euSpent / EU_PER_COMPUTATION;
        long remainder = euSpent % EU_PER_COMPUTATION + computationRemainder;
        produced += remainder / EU_PER_COMPUTATION;
        computationRemainder = remainder % EU_PER_COMPUTATION;
        if (produced <= 0) return;
        long total = computation + produced;
        computation = total > MAX_COMPUTATION ? MAX_COMPUTATION : total;
    }

    /**
     * Hands the computation produced this tick to every optical / cloud connector.
     * <p>
     * The packet's content <em>is</em> the computation - {@link QuantumDataPacket} stores a single long under the key
     * {@code computation} - so this is the same channel the Quantum Computer uses.
     */
    protected void outputComputation() {
        if (computation <= 0 || mDataOutHatches.isEmpty()) return;
        int hatchCount = 0;
        for (MTEHatchDataOutput hatch : mDataOutHatches) {
            if (hatch != null) hatchCount++;
        }
        if (hatchCount == 0) return;
        // Split the computation between the output hatches the way GT's Quantum Computer does. Giving every hatch
        // the full amount used to make two or more output hatches multiply the produced computation.
        long packetSize = computation / hatchCount;
        for (MTEHatchDataOutput hatch : mDataOutHatches) {
            if (hatch == null) continue;
            hatch.providePacket(new QuantumDataPacket(packetSize));
        }
        computation = 0;
    }

    @Override
    public void onPostTick(IGregTechTileEntity aBaseMetaTileEntity, long aTick) {
        super.onPostTick(aBaseMetaTileEntity, aTick);
        if (aBaseMetaTileEntity.isServerSide() && aTick % 20 == 0) outputComputation();
    }

    /**
     * Keeps the machine in a twenty-tick work cycle while there is energy to draw.
     * <p>
     * The design document specifies no recipe, only "burn EU and yield computation"; the machine therefore consumes
     * the maximum EU/t its energy hatches can deliver and converts it at {@value #EU_PER_COMPUTATION} EU per unit.
     */
    @Override
    public CheckRecipeResult checkProcessing() {
        long availableEu = getMaxInputEu();
        if (availableEu <= 0) {
            lEUt = 0;
            return CheckRecipeResultRegistry.NO_RECIPE;
        }

        mMaxProgresstime = 20;
        mEfficiency = 10_000;
        mEfficiencyIncrease = 10_000;
        lEUt = -availableEu;
        return CheckRecipeResultRegistry.SUCCESSFUL;
    }

    @Override
    public boolean onRunningTick(ItemStack aStack) {
        long euUsed = getActualEnergyUsage();
        if (!super.onRunningTick(aStack)) return false;
        produceComputation(euUsed);
        return true;
    }

    @Override
    protected void setProcessingLogicPower(gregtech.api.logic.ProcessingLogic logic) {
        super.setProcessingLogicPower(logic);
        logic.setUnlimitedTierSkips();
    }

    // ------------------------------------------------------------------ persistence

    @Override
    public void saveNBTData(NBTTagCompound aNBT) {
        super.saveNBTData(aNBT);
        aNBT.setLong("aruComputation", computation);
        aNBT.setLong("aruComputationRemainder", computationRemainder);
    }

    @Override
    public void loadNBTData(NBTTagCompound aNBT) {
        super.loadNBTData(aNBT);
        computation = aNBT.getLong("aruComputation");
        computationRemainder = aNBT.getLong("aruComputationRemainder");
    }

    // ------------------------------------------------------------------ looks

    @Override
    public ITexture[] getTexture(IGregTechTileEntity aBaseMetaTileEntity, ForgeDirection side, ForgeDirection aFacing,
        int colorIndex, boolean aActive, boolean redstoneLevel) {
        if (side == aFacing) {
            return Textures.BlockIcons.createTextureWithCasing(
                this,
                side,
                aFacing,
                aActive,
                OVERLAY_FRONT_RESEARCH_COMPLETER,
                OVERLAY_FRONT_RESEARCH_COMPLETER_GLOW,
                OVERLAY_FRONT_RESEARCH_COMPLETER_ACTIVE,
                OVERLAY_FRONT_RESEARCH_COMPLETER_ACTIVE_GLOW);
        }
        // Every other face: cut sandstone, as the design asks.
        return new ITexture[] { TextureFactory.of(Blocks.sandstone, 2) };
    }

    @Override
    public ITexture getCasingTexture() {
        // The controller wears cut sandstone on every face but the front.
        return TextureFactory.of(Blocks.sandstone, 2);
    }

    // ------------------------------------------------------------------ tooltip

    private static final int TOOLTIP_LINES = 24;

    /** Shorthand for a tooltip language key. */
    private static String lang(String suffix) {
        return StatCollector.translateToLocal("simplification.tooltip.aruReflection.tip." + suffix);
    }

    @Override
    protected MultiblockTooltipBuilder createTooltip() {
        final MultiblockTooltipBuilder tt = new MultiblockTooltipBuilder();
        tt.addMachineType("Computation Generator");
        for (int line = 1; line <= TOOLTIP_LINES; line++) {
            String key = "simplification.tooltip.aruReflection." + line;
            if (StatCollector.canTranslate(key)) tt.addInfo(StatCollector.translateToLocal(key));
        }
        tt.addSeparator()
            .addInfo(lang("consumes") + EU_PER_COMPUTATION + lang("perComputation"))
            .addSeparator()
            .beginStructureBlock(
                StructureBlueprintFile.width(shape),
                StructureBlueprintFile.height(shape),
                StructureBlueprintFile.depth(shape),
                false)
            .addController(lang("controllerWhere"))
            .addCasing(MIN_SMOOTH_QUARTZ + "+", lang("casing"), false)
            .addEnergyHatch("1+", lang("anyCasing"), 1)
            .addMaintenanceHatch("1", lang("anyCasing"), 1)
            .addOtherStructurePart(lang("laserTarget"), lang("anyCasing"), 1)
            .addOtherStructurePart(lang("dataOutput"), lang("anyCasing"), 1)
            .toolTipFinisher();
        return tt;
    }
}
