package com.torres.smoovcontroller;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;
import android.view.View;
import android.widget.ScrollView;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.lang.reflect.Method;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@LooperMode(LooperMode.Mode.PAUSED)
public class MainActivityDiagnosticsTest {
    @Test
    public void diagnosticUpdatesDoNotMoveEitherScrollView() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Method addDiagnostic = MainActivity.class.getDeclaredMethod("addDiagnostic", String.class);
        addDiagnostic.setAccessible(true);
        for (int i = 0; i < 50; i++) {
            addDiagnostic.invoke(activity, "Testereignis " + i);
        }
        ScrollView outer = activity.findViewById(R.id.mainScroll);
        ScrollView inner = activity.findViewById(R.id.diagnosticScroll);
        outer.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
        outer.layout(0, 0, 360, 640);
        shadowOf(Looper.getMainLooper()).idle();
        outer.scrollTo(0, 120);
        inner.scrollTo(0, 0);
        int outerBefore = outer.getScrollY();

        addDiagnostic.invoke(activity, "Neues Ereignis");
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(outerBefore, outer.getScrollY());
        assertEquals(0, inner.getScrollY());
        TextView log = activity.findViewById(R.id.tvDiagnostics);
        assertTrue(log.getText().toString().contains("Neues Ereignis"));
        activity.findViewById(R.id.btnToggleDiagnostics).performClick();
        outer.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
        outer.layout(0, 0, 360, 640);
        shadowOf(Looper.getMainLooper()).idle();
        outer.scrollTo(0, outerBefore);
        activity.findViewById(R.id.btnLatestDiagnostics).performClick();
        assertTrue(inner.getScrollY() > 0);
        assertEquals(outerBefore, outer.getScrollY());
        lifecycle.destroy();
    }
}
