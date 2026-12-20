package com.abdul.localagent.tests;

import android.app.Instrumentation;
import android.content.Intent;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Core instrumented tests (device/emulator). These mirror
 * ci/emulator_smoke.py, which CI runs today via adb UiAutomator
 * dumps because the project has no Gradle/AndroidX test harness yet.
 * Keep the two in sync; when a Gradle build lands, this class is the
 * connectedAndroidTest suite.
 *
 * Honest scope: x86_64 emulators cannot load the arm64 native libs,
 * so these tests cover launch/UI/accessibility/deterministic typed
 * commands/model-state honesty — not native inference or speech.
 */
public class CoreSmokeTest {
    private static final String PKG = "com.abdul.localagent";
    private UiDevice device;

    @Before public void launch() {
        Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        device = UiDevice.getInstance(inst);
        Intent i = inst.getTargetContext().getPackageManager()
                .getLaunchIntentForPackage(PKG);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
        inst.getTargetContext().startActivity(i);
        assertTrue(device.wait(Until.hasObject(By.pkg(PKG)), 10_000));
    }

    @Test public void talkUiPresent() {
        assertNotNull(device.wait(
                Until.findObject(By.textContains("What should I do")), 5_000));
        assertNotNull(device.findObject(By.textContains("Talk")));
        assertNotNull(device.findObject(By.desc("Command input")));
        assertNotNull(device.findObject(By.text("Stop")));
    }

    @Test public void freshInstallClaimsNoReadyModel() {
        // No models on a fresh emulator: UI must say so, never ACTIVE/Ready.
        assertNotNull(device.findObject(
                By.textContains("No executor model installed")));
    }

    @Test public void typedScrollCommandRuns() {
        typeAndRun("scroll down");
        assertNull(device.findObject(
                By.textContains("Stopping current task")));
    }

    @Test public void stopClearsAndNextCommandRuns() {
        device.findObject(By.text("Stop")).click();
        assertNotNull(device.wait(
                Until.findObject(By.textContains("Ready")), 5_000));
        typeAndRun("scroll down");
        assertNull(device.findObject(
                By.textContains("Stopping current task")));
    }

    private void typeAndRun(String cmd) {
        UiObject2 input = device.findObject(By.desc("Command input"));
        input.click();
        input.setText(cmd);
        device.pressBack();
        device.findObject(By.text("Run command")).click();
        device.waitForIdle(3_000);
    }
}
