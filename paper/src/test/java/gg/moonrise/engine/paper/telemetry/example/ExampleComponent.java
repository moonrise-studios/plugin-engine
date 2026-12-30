package gg.moonrise.engine.paper.telemetry.example;

import gg.moonrise.engine.telemetry.Telemetry;
import gg.moonrise.moss.spring.Disableable;
import gg.moonrise.moss.spring.Enableable;
import gg.moonrise.moss.spring.SpringComponent;

@SpringComponent
public class ExampleComponent implements Enableable, Disableable {

    private final Telemetry telemetry;

    public ExampleComponent(Telemetry telemetry) {
        this.telemetry = telemetry;
    }

    @Override
    public void onEnable() {
        telemetry.counts("lifecycle").increment("enabled");
    }

    @Override
    public void onDisable() {
        telemetry.counts("lifecycle").increment("disabled");
    }
}
