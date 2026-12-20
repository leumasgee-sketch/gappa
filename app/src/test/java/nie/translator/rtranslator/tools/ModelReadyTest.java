package nie.translator.rtranslator.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

/** Public build: the five model folders are enough; no family names list is needed. */
public class ModelReadyTest {
    @Test
    public void allModelsOkMeansReadyWithoutFamilyList() {
        Map<String, String> st = new LinkedHashMap<>();
        for (ModelStore.Model m : ModelStore.MODELS) st.put(m.label, ModelStore.OK);
        assertTrue(ModelStore.problemsOf(st).isEmpty());
    }

    @Test
    public void missingModelIsReported() {
        Map<String, String> st = new LinkedHashMap<>();
        st.put("English speech (Parakeet)", ModelStore.MISSING);
        assertEquals(1, ModelStore.problemsOf(st).size());
    }
}
