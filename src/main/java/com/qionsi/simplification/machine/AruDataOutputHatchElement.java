package com.qionsi.simplification.machine;

import java.util.Collections;
import java.util.List;

import net.minecraft.util.StatCollector;

import gregtech.api.interfaces.IHatchElement;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.util.IGTHatchAdder;
import tectech.thing.metaTileEntity.hatch.MTEHatchDataOutput;

/**
 * 阿如的倒影的算力输出仓元素：光学发送接口与云算力输出仓都继承自 {@link MTEHatchDataOutput}。
 * <p>
 * 这类舱室不是 GT 的标准 HatchElement，因此需要单独实现，供结构里任意平滑石英位置使用。
 */
public enum AruDataOutputHatchElement implements IHatchElement<MTEAruReflection> {

    INSTANCE;

    @Override
    public List<? extends Class<? extends IMetaTileEntity>> mteClasses() {
        return Collections.singletonList(MTEHatchDataOutput.class);
    }

    @Override
    public IGTHatchAdder<? super MTEAruReflection> adder() {
        return (machine, tileEntity, textureIndex) -> {
            if (tileEntity == null) return false;
            return machine.addDataOutputToMachineList(tileEntity, textureIndex);
        };
    }

    @Override
    public long count(MTEAruReflection machine) {
        return machine.mDataOutHatches.size();
    }

    @Override
    public String getDescriptionLangKey() {
        return "simplification.tooltip.aruReflection.tip.dataOutput";
    }

    @Override
    public String getDisplayName() {
        return StatCollector.translateToLocal(getDescriptionLangKey());
    }
}
