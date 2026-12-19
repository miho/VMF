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
package eu.mihosoft.vmf.runtime.core;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/** A delegated model operation. Only reflection on an actual model instance binds a receiver. */
public final class ModelMethod {
    /** Marks a generated declaration, excluding infrastructure, getters and construction hooks. */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    public @interface Declaration { }

    private static final ClassValue<List<ModelMethod>> DECLARATIONS = new ClassValue<>() {
        @Override protected List<ModelMethod> computeValue(Class<?> type) {
            return Arrays.stream(type.getMethods())
                    .filter(m -> m.isAnnotationPresent(Declaration.class)
                            && !m.isBridge() && !m.isSynthetic() && !Modifier.isStatic(m.getModifiers()))
                    .sorted(Comparator.comparing(Method::getName).thenComparing(Method::toGenericString))
                    .map(m -> new ModelMethod(m, null)).collect(Collectors.toUnmodifiableList());
        }
    };

    private final Method method;
    private final VObject receiver;

    private ModelMethod(Method method, VObject receiver) {
        this.method = method;
        this.receiver = receiver;
    }

    static List<ModelMethod> methods(Class<?> type, VObject receiver) {
        var declarations = DECLARATIONS.get(type);
        if (receiver == null || declarations.isEmpty()) return declarations;
        return declarations.stream().map(m -> new ModelMethod(m.method, receiver))
                .collect(Collectors.toUnmodifiableList());
    }

    /** @return the logical model method name */
    public String getName() { return method.getName(); }
    /** @return the declared return type, including type arguments and array dimensions */
    public java.lang.reflect.Type getReturnType() { return method.getGenericReturnType(); }
    /** @return declared parameter types in order, including the final array of a varargs method */
    public List<java.lang.reflect.Type> getArgumentTypes() { return List.of(method.getGenericParameterTypes()); }
    /** @return true for a variable argument list */
    public boolean isVarArgs() { return method.isVarArgs(); }
    /** @return whether the method has a callable receiver */
    public boolean canInvoke() { return receiver != null; }

    boolean matches(Class<?>[] parameters) {
        return Arrays.equals(method.getParameterTypes(), parameters);
    }

    /**
     * Calls the generated entry point, respecting the receiver's current behavior.
     * Cast a single reference array to Object or use {@link #invokeArguments(List)} to keep it intact.
     * @param arguments arguments in declaration order, with a packed or expanded varargs tail
     * @return the result or null for a void method
     * @throws IllegalStateException for type metadata or a read-only view
     * @throws IllegalArgumentException for an invalid argument list
     */
    public Object invoke(Object... arguments) {
        if (receiver == null) throw new IllegalStateException("No callable receiver for " + method);
        if (arguments == null) throw new IllegalArgumentException("Expected an argument list for " + method);
        try {
            return method.invoke(receiver, method.isVarArgs() ? pack(arguments) : arguments);
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new IllegalStateException("Cannot invoke " + method, cause);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("Cannot access " + method, failure);
        }
    }

    /** @param arguments one value per argument, including any array values
     *  @return the result of the call */
    public Object invokeArguments(List<?> arguments) { return invoke(arguments.toArray()); }

    private Object[] pack(Object[] args) {
        int fixed = method.getParameterCount() - 1;
        Class<?> array = method.getParameterTypes()[fixed];
        if (args.length < fixed) throw new IllegalArgumentException("Missing arguments for " + method);
        if (args.length == fixed + 1 && (args[fixed] == null || array.isInstance(args[fixed]))) return args;
        Object[] packed = Arrays.copyOf(args, fixed + 1, Object[].class);
        Object tail = Array.newInstance(array.getComponentType(), args.length - fixed);
        for (int i = fixed; i < args.length; i++) Array.set(tail, i - fixed, args[i]);
        packed[fixed] = tail;
        return packed;
    }
}
