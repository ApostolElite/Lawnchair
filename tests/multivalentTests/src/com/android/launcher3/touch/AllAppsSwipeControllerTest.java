package com.android.launcher3.touch;

import static com.android.app.animation.Interpolators.EMPHASIZED;
import static com.android.app.animation.Interpolators.LINEAR;
import static com.android.launcher3.states.StateAnimationConfig.ANIM_DEPTH;
import static com.android.launcher3.states.StateAnimationConfig.ANIM_HOTSEAT_SCALE;
import static com.android.launcher3.states.StateAnimationConfig.ANIM_SCRIM_FADE;
import static com.android.launcher3.states.StateAnimationConfig.ANIM_VERTICAL_PROGRESS;
import static com.android.launcher3.states.StateAnimationConfig.ANIM_WORKSPACE_SCALE;

import static org.junit.Assert.assertEquals;

import android.view.animation.Interpolator;

import androidx.test.filters.SmallTest;
import androidx.test.runner.AndroidJUnit4;

import com.android.launcher3.states.StateAnimationConfig;

import org.junit.Test;
import org.junit.runner.RunWith;

@SmallTest
@RunWith(AndroidJUnit4.class)
public class AllAppsSwipeControllerTest {
    private static final float EPSILON = 0.0001f;

    @Test
    public void homeAndBack_revealWorkspaceWithSheet() {
        assertPhoneMotion(new StateAnimationConfig(), false, EMPHASIZED);
    }

    @Test
    public void dragAndReverse_followFingerInBothDirections() {
        for (boolean opening : new boolean[] {true, false}) {
            StateAnimationConfig config = new StateAnimationConfig();
            config.animProps |= StateAnimationConfig.USER_CONTROLLED;
            assertPhoneMotion(config, opening, LINEAR);
        }
    }

    @Test
    public void tablet_preservesDelayedScrimOnClose() {
        StateAnimationConfig config = new StateAnimationConfig();
        AllAppsSwipeController.applySheetConfig(config, false, false);
        Interpolator scrim = config.getInterpolator(ANIM_SCRIM_FADE, LINEAR);
        assertEquals(0f, scrim.getInterpolation(0.4f), EPSILON);
        assertEquals(1f, scrim.getInterpolation(1f), EPSILON);
    }

    private static void assertPhoneMotion(StateAnimationConfig config, boolean opening,
            Interpolator expected) {
        AllAppsSwipeController.applySheetConfig(config, true, opening);
        for (int property : new int[] {ANIM_VERTICAL_PROGRESS, ANIM_SCRIM_FADE, ANIM_DEPTH,
                ANIM_WORKSPACE_SCALE, ANIM_HOTSEAT_SCALE}) {
            Interpolator actual = config.getInterpolator(property, LINEAR);
            for (float t : new float[] {0f, 0.25f, 0.5f, 0.85f, 0.6f, 0.1f, 1f}) {
                assertEquals(expected.getInterpolation(t), actual.getInterpolation(t), EPSILON);
            }
        }
    }
}
