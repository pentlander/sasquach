package com.pentlander.sasquach.runtime.bootstrap;

import static com.pentlander.sasquach.runtime.bootstrap.Bootstrap.bootstrapMethodTypeDesc;
import static com.pentlander.sasquach.runtime.bootstrap.Bootstrap.methodHandleDesc;

import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodHandles.Lookup;
import java.lang.invoke.MethodType;

/**
 * Single bootstrap for all derived trait implementations.
 * <p>
 * Bootstrap args packed into {@code Object[]}:
 * <ul>
 *   <li>[0..N-1] = field names (String)</li>
 *   <li>[N..2N-1] = provider module class names for each field (String, e.g. "std/Int")</li>
 * </ul>
 * The call site name is the trait function name (e.g. "equals", "toString", "hashCode").
 * All method handles are resolved at link time; runtime just invokes cached handles.
 */
public final class DeriveDispatch {
  private static final MethodTypeDesc MTD_BOOTSTRAP =
      bootstrapMethodTypeDesc(Object[].class);

  public static final DirectMethodHandleDesc MHD_BOOTSTRAP = methodHandleDesc(
      DeriveDispatch.class, "bootstrap", MTD_BOOTSTRAP);

  public static CallSite bootstrap(Lookup caller, String name, MethodType type,
      Object[] args) throws Exception {
    int numFields = args.length / 2;
    var fieldNames = new String[numFields];
    var providerModules = new String[numFields];
    for (int i = 0; i < numFields; i++) {
      fieldNames[i] = (String) args[i];
      providerModules[i] = (String) args[numFields + i];
    }

    var loader = caller.lookupClass().getClassLoader();
    var structClass = type.parameterType(0);

    // Resolve field getter handles at link time
    var fieldGetters = new MethodHandle[numFields];
    for (int i = 0; i < numFields; i++) {
      var field = structClass.getField(fieldNames[i]);
      fieldGetters[i] = caller.findGetter(structClass, fieldNames[i], field.getType())
          .asType(MethodType.methodType(Object.class, structClass));
    }

    // Resolve trait function handles from provider modules
    var traitFuncs = new MethodHandle[numFields];
    for (int i = 0; i < numFields; i++) {
      traitFuncs[i] = resolveTraitFunc(name, providerModules[i], loader);
    }

    // Build and bind the impl
    var implLookup = MethodHandles.lookup();
    var bound = switch (name) {
      case "equals" -> {
        var mh = implLookup.findStatic(DeriveDispatch.class, "equalsImpl",
            MethodType.methodType(boolean.class, MethodHandle[].class, MethodHandle[].class,
                Object.class, Object.class));
        yield MethodHandles.insertArguments(mh, 0, fieldGetters, traitFuncs);
      }
      case "toString" -> {
        var mh = implLookup.findStatic(DeriveDispatch.class, "toStringImpl",
            MethodType.methodType(String.class, String[].class, MethodHandle[].class,
                MethodHandle[].class, Object.class));
        yield MethodHandles.insertArguments(mh, 0,
            (Object) fieldNames, fieldGetters, traitFuncs);
      }
      case "hashCode" -> {
        var mh = implLookup.findStatic(DeriveDispatch.class, "hashCodeImpl",
            MethodType.methodType(int.class, MethodHandle[].class, MethodHandle[].class,
                Object.class));
        yield MethodHandles.insertArguments(mh, 0, fieldGetters, traitFuncs);
      }
      default -> throw new IllegalArgumentException("Unknown derive function: " + name);
    };

    return new ConstantCallSite(bound.asType(type));
  }

  /**
   * Resolve a trait function handle from a provider module.
   * Loads the module class, gets its INSTANCE, finds the method by name,
   * and returns a handle adapted to work with Object args.
   */
  private static MethodHandle resolveTraitFunc(String funcName, String moduleName,
      ClassLoader loader) throws Exception {
    var moduleClass = Class.forName(moduleName.replace('/', '.'), true, loader);
    var instance = moduleClass.getField("INSTANCE").get(null);

    // Find the trait function method on the module class by name
    java.lang.reflect.Method method = null;
    for (var m : moduleClass.getDeclaredMethods()) {
      if (m.getName().equals(funcName)) {
        method = m;
        break;
      }
    }
    if (method == null) {
      throw new RuntimeException("Module '%s' has no method '%s'".formatted(moduleName, funcName));
    }

    // Unreflect and adapt: bind the module instance, adapt param types to Object
    var mh = MethodHandles.lookup().unreflect(method).bindTo(instance);
    // Adapt to uniform signature based on function name
    return switch (funcName) {
      case "equals" -> mh.asType(MethodType.methodType(boolean.class, Object.class, Object.class));
      case "toString" -> mh.asType(MethodType.methodType(String.class, Object.class));
      case "hashCode" -> mh.asType(MethodType.methodType(int.class, Object.class));
      default -> throw new IllegalArgumentException("Unknown trait function: " + funcName);
    };
  }

  // --- Impl methods: all handles pre-resolved at link time ---

  public static boolean equalsImpl(MethodHandle[] fieldGetters, MethodHandle[] traitEquals,
      Object a, Object b) throws Throwable {
    if (a == b) return true;
    if (a == null || b == null) return false;
    if (a.getClass() != b.getClass()) return false;

    for (int i = 0; i < fieldGetters.length; i++) {
      if (!(boolean) traitEquals[i].invokeExact(
          fieldGetters[i].invoke(a), fieldGetters[i].invoke(b))) {
        return false;
      }
    }
    return true;
  }

  public static String toStringImpl(String[] fieldNames, MethodHandle[] fieldGetters,
      MethodHandle[] traitToString, Object value) throws Throwable {
    var sb = new StringBuilder("{ ");
    for (int i = 0; i < fieldGetters.length; i++) {
      if (i > 0) sb.append(", ");
      sb.append(fieldNames[i]).append(": ");
      sb.append((String) traitToString[i].invokeExact(fieldGetters[i].invoke(value)));
    }
    sb.append(" }");
    return sb.toString();
  }

  public static int hashCodeImpl(MethodHandle[] fieldGetters, MethodHandle[] traitHash,
      Object value) throws Throwable {
    int result = 1;
    for (int i = 0; i < fieldGetters.length; i++) {
      result = result * 31 + (int) traitHash[i].invokeExact(fieldGetters[i].invoke(value));
    }
    return result;
  }
}
