package com.qionsi.simplification.machine;

import java.lang.reflect.Method;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import com.cleanroommc.modularui.api.drawable.IDrawable;
import com.cleanroommc.modularui.screen.RichTooltip;
import com.cleanroommc.modularui.value.sync.BooleanSyncValue;
import com.cleanroommc.modularui.value.sync.PanelSyncManager;
import com.cleanroommc.modularui.widgets.ToggleButton;
import com.qionsi.simplification.MyMod;

import gregtech.common.gui.modularui.multiblock.base.MTEMultiBlockBaseGui;

/**
 * 跨 GTNH 版本的 GUI 兼容层。
 *
 * <h2>为什么需要它</h2>
 *
 * {@code MTEMultiBlockBaseGui.createDisableableToggleButton} changed signature between GTNH releases:
 *
 * <ul>
 * <li><b>2.9.0 / GT5U 5.09.54.265</b> - {@code (BooleanSyncValue, BooleanSupplier, IDrawable, IDrawable,
 * Consumer&lt;RichTooltip&gt;)}</li>
 * <li><b>2.9.2 / GT5U 5.09.54.277</b> - the same, with {@code PanelSyncManager} prepended as the first argument</li>
 * </ul>
 *
 * A direct call therefore only compiles against one of them. Reflection keeps one jar working on both, which is what
 * this addon needs because its {@code gtnhVersion} moves between the two.
 *
 * <p>
 * The 2.9.2 overload also registers a {@code "condition"} sync value internally, but since every button here passes
 * {@code () -> true} the on/off behaviour is identical on both versions.
 */
final class GuiCompat {

    private GuiCompat() {}

    /**
     * Creates a disableable toggle button on whichever GTNH version is present.
     *
     * @return the button, or {@code null} if neither overload could be found (the caller then simply has no button,
     *         which is better than crashing the machine's GUI)
     */
    static ToggleButton createDisableableToggleButton(MTEMultiBlockBaseGui<?> gui, PanelSyncManager syncManager,
        BooleanSyncValue value, BooleanSupplier supplier, IDrawable off, IDrawable on, Consumer<RichTooltip> tooltip) {
        Method withSyncManager = find(gui, 6);
        if (withSyncManager != null) {
            return invoke(gui, withSyncManager, new Object[] { syncManager, value, supplier, off, on, tooltip });
        }
        Method withoutSyncManager = find(gui, 5);
        if (withoutSyncManager != null) {
            return invoke(gui, withoutSyncManager, new Object[] { value, supplier, off, on, tooltip });
        }
        MyMod.LOG.error(
            "Neither createDisableableToggleButton overload was found on {}. The machine's wireless switch will be "
                + "missing from its GUI; this means the GTNH version is not one this addon knows about.",
            gui.getClass()
                .getName());
        return null;
    }

    private static Method find(MTEMultiBlockBaseGui<?> gui, int parameterCount) {
        for (Class<?> type = gui.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                if (method.getName()
                    .equals("createDisableableToggleButton") && method.getParameterTypes().length == parameterCount) {
                    method.setAccessible(true);
                    return method;
                }
            }
        }
        return null;
    }

    private static ToggleButton invoke(MTEMultiBlockBaseGui<?> gui, Method method, Object[] arguments) {
        try {
            return (ToggleButton) method.invoke(gui, arguments);
        } catch (Throwable t) {
            MyMod.LOG.error("Could not create the wireless switch button; it will be missing from the GUI.", t);
            return null;
        }
    }
}
