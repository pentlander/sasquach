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
import java.util.Objects;

/**
 * Single bootstrap for all derived trait implementations.
 * <p>
 * Bootstrap args packed into {@code Object[]}:
 * <ul>
 *   <li>field names (String) in order</li>
 * </ul>
 * All field getter handles are resolved at link time.
 * Field comparison/hashing uses {@link Objects#equals}, {@link Objects#hashCode},
 * and {@link Objects#toString} — correct for all JVM types.
 */
public final class DeriveDispatch {
  private static final MethodTypeDesc MTD_BOOTSTRAP =
      bootstrapMethodTypeDesc(Object[].class);

  public static final DirectMethodHandleDesc MHD_BOOTSTRAP = methodHandleDesc(
      DeriveDispatch.class, "bootstrap", MTD_BOOTSTRAP);

  public static CallSite bootstrap(Lookup caller, String name, MethodType type,
      Object[] args) throws Exception {
    int numFields = args.length;
    var fieldNames = new String[numFields];
    for (int i = 0; i < numFields; i++) {
      fieldNames[i] = (String) args[i];
    }

    // Resolve field getter handles at link time
    var structClass = type.parameterType(0);
    var fieldGetters = new MethodHandle[numFields];
    for (int i = 0; i < numFields; i++) {
      var field = structClass.getField(fieldNames[i]);
      fieldGetters[i] = caller.findGetter(structClass, fieldNames[i], field.getType())
          .asType(MethodType.methodType(Object.class, structClass));
    }

    // Build and bind the impl
    var implLookup = MethodHandles.lookup();
    var bound = switch (name) {
      case "equals" -> {
        var mh = implLookup.findStatic(DeriveDispatch.class, "equalsImpl",
            MethodType.methodType(boolean.class, MethodHandle[].class,
                Object.class, Object.class));
        yield MethodHandles.insertArguments(mh, 0, (Object) fieldGetters);
      }
      case "toString" -> {
        var mh = implLookup.findStatic(DeriveDispatch.class, "toStringImpl",
            MethodType.methodType(String.class, String[].class, MethodHandle[].class,
                Object.class));
        yield MethodHandles.insertArguments(mh, 0, (Object) fieldNames, fieldGetters);
      }
      case "hashCode" -> {
        var mh = implLookup.findStatic(DeriveDispatch.class, "hashCodeImpl",
            MethodType.methodType(int.class, MethodHandle[].class,
                Object.class));
        yield MethodHandles.insertArguments(mh, 0, (Object) fieldGetters);
      }
      default -> throw new IllegalArgumentException("Unknown derive function: " + name);
    };

    return new ConstantCallSite(bound.asType(type));
  }

  // --- Impl methods: all field getters pre-resolved at link time ---

  public static boolean equalsImpl(MethodHandle[] fieldGetters,
      Object a, Object b) throws Throwable {
    if (a == b) return true;
    if (a == null || b == null) return false;
    if (a.getClass() != b.getClass()) return false;

    for (var getter : fieldGetters) {
      if (!Objects.equals(getter.invoke(a), getter.invoke(b))) return false;
    }
    return true;
  }

  public static String toStringImpl(String[] fieldNames, MethodHandle[] fieldGetters,
      Object value) throws Throwable {
    var sb = new StringBuilder("{ ");
    for (int i = 0; i < fieldGetters.length; i++) {
      if (i > 0) sb.append(", ");
      sb.append(fieldNames[i]).append(": ");
      sb.append(Objects.toString(fieldGetters[i].invoke(value)));
    }
    sb.append(" }");
    return sb.toString();
  }

  public static int hashCodeImpl(MethodHandle[] fieldGetters,
      Object value) throws Throwable {
    int result = 1;
    for (var getter : fieldGetters) {
      result = result * 31 + Objects.hashCode(getter.invoke(value));
    }
    return result;
  }
}
