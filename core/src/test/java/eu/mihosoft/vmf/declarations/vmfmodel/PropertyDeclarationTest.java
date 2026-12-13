/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
 * Copyright 2017-2019 Goethe Center for Scientific Computing, University Frankfurt. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * If you use this software for scientific research then please cite the following publication(s):
 *
 * M. Hoffer, C. Poliwoda, & G. Wittum. (2013). Visual reflection library:
 * a framework for declarative GUI programming on the Java platform.
 * Computing and Visualization in Science, 2013, 16(4),
 * 181–192. http://doi.org/10.1007/s00791-014-0230-y
 */
package eu.mihosoft.vmf.declarations.vmfmodel;

import eu.mihosoft.vmf.core.Contains;
import eu.mihosoft.vmf.core.Container;
import eu.mihosoft.vmf.core.Model;
import eu.mihosoft.vmf.core.ModelType;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.Test;
import static org.junit.Assert.*;

interface MissingName { String get(); }
interface ExistingNames { String getname(); boolean isready(); String getURL(); }
interface ScalarOwner { @Contains String getName(); }
interface ScalarChild { @Container int getParent(); }
interface TwoRoles { @Contains @Container TwoRoles getNode(); }
interface ManyParents { @Container ManyParents[] getParents(); }
interface InvalidOwner { @Contains(opposite = "owner") InvalidChild getChild(); }
interface InvalidChild { InvalidOwner getOwner(); }

public class PropertyDeclarationTest {
    @Test
    public void badContainmentFailsBeforeRendering() {
        rejects("getName", "@Contains", ScalarOwner.class);
        rejects("getParent", "@Container", ScalarChild.class);
        rejects("getNode", "both @Container and @Contains", TwoRoles.class);
        rejects("getParents", "single parent", ManyParents.class);
        rejects("getChild", "@Container", InvalidOwner.class, InvalidChild.class);
    }

    private static void rejects(String name, String reason, Class<?>... declarations) {
        String message = assertThrows(IllegalArgumentException.class,
                () -> Model.newInstance(declarations)).getMessage();
        assertTrue(message, message.contains(name) && message.contains(reason));
    }

    @Test
    public void legacyNamesHaveActionableDiagnosticsButStayUsable() {
        rejects("get()", "Missing property name", MissingName.class);
        var logger = Logger.getLogger(ModelType.class.getName());
        List<String> messages = new ArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) {
                if (record.getMessage().contains(ExistingNames.class.getName())) messages.add(record.getMessage());
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        logger.addHandler(handler);
        try {
            var model = Model.newInstance(ExistingNames.class);
            assertEquals(3, model.getTypes().get(0).getProperties().size());
            assertEquals(2, messages.size());
            assertTrue(messages.stream().anyMatch(m -> m.contains("getname()") && m.contains("getName()")));
            assertTrue(messages.stream().anyMatch(m -> m.contains("isready()") && m.contains("isReady()")));
        } finally {
            logger.removeHandler(handler);
        }
    }
}
