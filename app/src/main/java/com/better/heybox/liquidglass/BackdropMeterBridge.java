package com.better.heybox.liquidglass;

import com.example.liquidglass.BackdropLuminanceMeter;
import com.example.liquidglass.LiquidGlassView;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;

public final class BackdropMeterBridge {

    private final BackdropLuminanceMeter meter;

    public BackdropMeterBridge(LiquidGlassView view, Function1<? super Float, Unit> callback) {
        this.meter = new BackdropLuminanceMeter(view, callback);
    }

    public boolean isOverLight() {
        return meter.isOverLight();
    }

    public void start() {
        meter.start();
    }

    public void stop() {
        meter.stop();
    }
}
