package com.qionsi.simplification;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.SidedProxy;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLLoadCompleteEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;

@Mod(
    modid = MyMod.MODID,
    version = Tags.VERSION,
    name = "simplification",
    acceptedMinecraftVersions = "[1.7.10]",
    dependencies = "required-after:gregtech")
public class MyMod {

    public static final String MODID = "simplification";
    public static final Logger LOG = LogManager.getLogger(MODID);

    @SidedProxy(
        clientSide = "com.qionsi.simplification.ClientProxy",
        serverSide = "com.qionsi.simplification.CommonProxy")
    public static CommonProxy proxy;

    @Mod.EventHandler
    // preInit "Run before anything else. Read your config, create blocks, items, etc, and register them with the
    // GameRegistry." (Remove if not needed)
    public void preInit(FMLPreInitializationEvent event) {
        proxy.preInit(event);
    }

    @Mod.EventHandler
    // load "Do your mod setup. Build whatever data structures you care about. Register recipes." (Remove if not needed)
    public void init(FMLInitializationEvent event) {
        proxy.init(event);
    }

    @Mod.EventHandler
    // postInit "Handle interaction with other mods, complete your setup based on this." (Remove if not needed)
    public void postInit(FMLPostInitializationEvent event) {
        proxy.postInit(event);
    }

    /**
     * 所有模组的 init 都结束之后，补注册依赖别的模组静态注册表的配方。
     * <p>
     * {@code FMLLoadCompleteEvent} is an FML event, so it has to be handled with {@code @Mod.EventHandler}. Putting a
     * {@code @SubscribeEvent} method on {@code MinecraftForge.EVENT_BUS} throws
     * {@code IllegalArgumentException: has @SubscribeEvent annotation, but ... is not a Forge event} at startup, which
     * is exactly what happened when this was first wired up and made the game fail to start.
     * <p>
     * What needs it: the Molecular Polymer Fabricator's controller recipe. Its 细菌培养罐 ingredient
     * ({@code bartworks.common.loaders.ItemRegistry.vat}) is still null when GT's postload runs, and that machine is
     * not
     * in {@code GregTechAPI.METATILEENTITIES} either, so waiting for the end of loading is the only remaining option.
     */
    @Mod.EventHandler
    public void loadComplete(FMLLoadCompleteEvent event) {
        com.qionsi.simplification.recipe.MolecularPolymerRecipes.retryControllerRecipe();
    }

    @Mod.EventHandler
    // register server commands in this event handler (Remove if not needed)
    public void serverStarting(FMLServerStartingEvent event) {
        proxy.serverStarting(event);
    }
}
