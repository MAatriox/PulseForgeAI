package com.pulseforge.nutrition;

import com.pulseforge.Fixtures;
import com.pulseforge.ScriptedLlm;
import com.pulseforge.domain.EnergySufficiencyReport;
import com.pulseforge.domain.MealLog;
import com.pulseforge.domain.TrainingGoal;
import com.pulseforge.facade.PulseForgeFacade;
import com.pulseforge.llm.ModelInferenceException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** F02 {@link VisionNutritionService} and F04 {@link EnergyBalanceCalculator}. */
class NutritionTest {

    @TempDir
    Path tmp;

    @Test
    void energyStatusesAndProteinDeficit() {
        PulseForgeFacade f = Fixtures.facade(ScriptedLlm.failing());
        f.updateProfile("T", 25, "M", 80, 180, TrainingGoal.GENERAL_FITNESS);   // BMR 1805, protein 144 g
        EnergySufficiencyReport r = f.reconcileEnergyBalance(false);
        assertEquals(EnergySufficiencyReport.Status.UNDER_FUELED, r.getStatus());
        assertEquals(1805, r.getBmr(), 0.5);
        r = f.addManualMeal("Big meal", 1800, 100, 200, 60, "");
        assertEquals(EnergySufficiencyReport.Status.SUFFICED, r.getStatus());
        assertEquals(44, r.proteinDeficitG(), 0.5);
        r = f.addManualMeal("Feast", 1500, 60, 150, 70, "");
        assertEquals(EnergySufficiencyReport.Status.HYPER_CALORIC_SURPLUS, r.getStatus());
        assertEquals(0, r.proteinDeficitG(), 0.01, "deficit never goes negative");
    }

    @Test
    void manualMealValidation() {
        PulseForgeFacade f = Fixtures.facade(ScriptedLlm.failing());
        assertThrows(IllegalArgumentException.class, () -> f.addManualMeal("Bad", -5, 0, 0, 0, ""));
        assertThrows(IllegalArgumentException.class, () -> f.addManualMeal(" ", 100, 0, 0, 0, ""));
        assertEquals(0, f.getProfile().getMeals().size());
        f.addManualMeal("Zero-calorie drink", 0, 0, 0, 0, "");   // boundary: 0 kcal is allowed
        assertEquals(1, f.getProfile().getMeals().size());
    }

    @Test
    void hybridAdviceUsesLlmThenFallsBackToRules() {
        ScriptedLlm llm = new ScriptedLlm("- Eat 40 g protein now");
        PulseForgeFacade f = Fixtures.facade(llm);
        EnergySufficiencyReport r = f.reconcileEnergyBalance(true);
        assertTrue(r.getAdviceSource().startsWith("AI"));
        assertTrue(llm.requests.get(0).messages().get(0).text().contains("net"), "prompt grounded in computed numbers");
        assertEquals(1, f.getProfile().getCoachNotes().size());
        r = f.reconcileEnergyBalance(true);   // script exhausted -> model failure
        assertTrue(r.getAdviceSource().startsWith("Rule-based"));
        assertFalse(r.getAdvice().isBlank());
    }

    @Test
    void visionJsonBecomesUnsavedMealUntilConfirmed() throws Exception {
        Path img = Files.write(tmp.resolve("meal.png"), new byte[]{(byte) 0x89, 'P', 'N', 'G', 1, 2, 3});
        ScriptedLlm llm = new ScriptedLlm(
                "{\"foods\":[{\"name\":\"Grilled chicken\",\"portion\":\"150 g\",\"calories\":250,\"protein_g\":45,\"carbs_g\":0,\"fat_g\":6},"
                        + "{\"name\":\"Rice\",\"portion\":\"1 cup\",\"calories\":200,\"protein_g\":4,\"carbs_g\":45,\"fat_g\":0.5}],\"confidence\":0.86,\"issue\":\"\"}");
        PulseForgeFacade f = Fixtures.facade(llm);
        MealLog meal = f.analyzeMealPhoto(img, "lunch");
        assertEquals(2, meal.getItems().size());
        assertEquals(450, meal.totalCalories(), 0.01);
        assertEquals(MealLog.Source.VISION_AI, meal.getSource());
        assertTrue(llm.requests.get(0).messages().get(0).hasImage());
        assertTrue(llm.requests.get(0).jsonMode());
        assertEquals(0, f.getProfile().getMeals().size(), "not saved before confirmation");
        f.confirmMeal(meal);
        assertEquals(1, f.getProfile().getMeals().size());
    }

    @Test
    void visionErrorCases() throws Exception {
        Path img = Files.write(tmp.resolve("meal.png"), new byte[]{(byte) 0x89, 'P', 'N', 'G', 1, 2, 3});
        Path txt = Files.writeString(tmp.resolve("notes.txt"), "hello");
        PulseForgeFacade f = Fixtures.facade(new ScriptedLlm(
                "{\"foods\":[],\"confidence\":0.1,\"issue\":\"image is too blurry\"}", "not json at all"));
        assertThrows(UnrecognizedFoodException.class, () -> f.analyzeMealPhoto(img, ""));
        assertThrows(ModelInferenceException.class, () -> f.analyzeMealPhoto(img, ""));
        assertThrows(IOException.class, () -> f.analyzeMealPhoto(tmp.resolve("nope.png"), ""));
        assertThrows(IOException.class, () -> f.analyzeMealPhoto(txt, ""));
    }
}
