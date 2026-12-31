package org.red5.io.object;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;

import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.red5.io.AllowClasses;

public class InputTest {

    /** only the black-list */
    @Rule
    public AllowClasses allowClasses = new AllowClasses();

    @BeforeClass
    public static void setup() throws IOException {
        Deserializer.loadBlackList();
    }

    @Test
    public void testClassFilter() {
        for (String name : new String[] { "org.red5.io.TestJavaBean", "com.example.Bean" }) {
            assertTrue(String.format("Class creation should be allowed: '%s'", name), BaseInput.classAllowed(name));
        }
        for (String name : new String[] { "org.springframework.jmx.support.JmxUtils", "java.util.Calendar", "java.sql.ResultSet" }) {
            assertFalse(String.format("Class creation should NOT be allowed: '%s'", name), BaseInput.classAllowed(name));
        }
    }
}
