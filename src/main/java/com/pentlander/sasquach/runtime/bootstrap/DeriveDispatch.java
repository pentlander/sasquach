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

  public static final DirectMethodHandleDesc MHD_BOOTSTRAP_SUM = methodHandleDesc(
      DeriveDispatch.class, "bootstrapSum", MTD_BOOTSTRAP);

  private static final Lookup IMPL_LOOKUP = MethodHandles.lookup();

  public static CallSite bootstrap(Lookup caller, String name, MethodType type,
      Object[] args) throws Exception {
    // Args layout: [targetClassDesc, fieldName0, ..., provider0, ...]
    var structClass = (Class<?>) args[0];
    int numFields = (args.length - 1) / 2;
    var fieldNames = new String[numFields];
    var providerModules = new String[numFields];
    for (int i = 0; i < numFields; i++) {
      fieldNames[i] = (String) args[1 + i];
      providerModules[i] = (String) args[1 + numFields + i];
    }

    var loader = caller.lookupClass().getClassLoader();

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
        yield MethodHandles.insertArguments(mh, 0, fieldNames, fieldGetters, traitFuncs);
      }
      case "hashCode" -> {
        var mh = implLookup.findStatic(DeriveDispatch.class, "hashCodeImpl",
            MethodType.methodType(int.class, MethodHandle[].class, MethodHandle[].class,
                Object.class));
        yield MethodHandles.insertArguments(mh, 0, fieldGetters, traitFuncs);
      }
      case "serialize" -> {
        var structName = simpleStructName(structClass);
        var callStructValue = StructDispatch.resolveStructCall("structValue", 3);
        var callField = StructDispatch.resolveStructCall("field", 2);

        var mh = implLookup.findStatic(DeriveDispatch.class, "serializeStructImpl",
            MethodType.methodType(Object.class, String.class, String[].class,
                MethodHandle[].class, MethodHandle[].class,
                MethodHandle.class, MethodHandle.class,
                Object.class, Object.class));
        yield MethodHandles.insertArguments(mh, 0, structName, fieldNames, fieldGetters, traitFuncs,
            callStructValue, callField);
      }
      case "deserialize" -> {
        var structName = simpleStructName(structClass);
        // callStructValue: (receiver, name, numFields, body) -> Result
        var callStructValue = StructDispatch.resolveStructCall("structValue", 3);

        // Resolve the struct constructor: new Person(name, age, ...)
        var constructor = structClass.getConstructors()[0];
        var ctorHandle = caller.unreflectConstructor(constructor);

        // Resolve Result.Ok class and constructor for wrapping/unwrapping
        var okClass = Class.forName("std.Result$Ok", true, loader);
        var okCtorJava = okClass.getConstructors()[0];
        var okCtor = caller.unreflectConstructor(okCtorJava)
            .asType(MethodType.methodType(Object.class, Object.class));

        var mh = implLookup.findStatic(DeriveDispatch.class, "deserializeStructImpl",
            MethodType.methodType(Object.class, String.class, String[].class,
                MethodHandle[].class, MethodHandle.class, MethodHandle.class,
                MethodHandle.class, Class.class,
                Object.class));
        yield MethodHandles.insertArguments(mh, 0, structName, fieldNames, traitFuncs,
            ctorHandle, callStructValue, okCtor, okClass);
      }
      default -> throw new IllegalArgumentException("Unknown derive function: " + name);
    };

    return new ConstantCallSite(bound.asType(type));
  }

  /** Extract simple type name: "main.Main$Person" -> "Person" */
  private static String simpleStructName(Class<?> structClass) {
    var fullName = structClass.getName();
    return fullName.substring(fullName.lastIndexOf('$') + 1);
  }

  /**
   * Bootstrap for sum type derives.
   * <p>
   * Args layout: [numVariants, variantClass0, variantName0, numFields0,
   *               field0_0, provider0_0, ..., variantClass1, variantName1, numFields1, ...]
   */
  public static CallSite bootstrapSum(Lookup caller, String name, MethodType type,
      Object[] args) throws Exception {
    int numVariants = (int) args[0];
    var loader = caller.lookupClass().getClassLoader();

    var variantClasses = new Class<?>[numVariants];
    var variantNames = new String[numVariants];
    var variantFieldGetters = new MethodHandle[numVariants][];
    var variantTraitFuncs = new MethodHandle[numVariants][];
    var variantFieldNames = new String[numVariants][];

    int idx = 1;
    for (int v = 0; v < numVariants; v++) {
      variantClasses[v] = (Class<?>) args[idx++];
      variantNames[v] = (String) args[idx++];
      int numFields = (int) args[idx++];

      variantFieldGetters[v] = new MethodHandle[numFields];
      variantTraitFuncs[v] = new MethodHandle[numFields];
      variantFieldNames[v] = new String[numFields];

      for (int f = 0; f < numFields; f++) {
        var fieldName = (String) args[idx++];
        var providerModule = (String) args[idx++];
        variantFieldNames[v][f] = fieldName;

        var field = variantClasses[v].getField(fieldName);
        variantFieldGetters[v][f] = caller.findGetter(variantClasses[v], fieldName, field.getType())
            .asType(MethodType.methodType(Object.class, Object.class));
        variantTraitFuncs[v][f] = resolveTraitFunc(name, providerModule, loader);
      }
    }

    var implLookup = MethodHandles.lookup();
    var bound = switch (name) {
      case "equals" -> {
        var mh = implLookup.findStatic(DeriveDispatch.class, "sumEqualsImpl",
            MethodType.methodType(boolean.class, Class[].class, MethodHandle[][].class,
                MethodHandle[][].class, Object.class, Object.class));
        yield MethodHandles.insertArguments(mh, 0,
            variantClasses, variantFieldGetters, variantTraitFuncs);
      }
      case "toString" -> {
        var mh = implLookup.findStatic(DeriveDispatch.class, "sumToStringImpl",
            MethodType.methodType(String.class, Class[].class, String[].class,
                String[][].class, MethodHandle[][].class, MethodHandle[][].class, Object.class));
        yield MethodHandles.insertArguments(mh, 0,
            variantClasses, variantNames, variantFieldNames, variantFieldGetters, variantTraitFuncs);
      }
      case "hashCode" -> {
        var mh = implLookup.findStatic(DeriveDispatch.class, "sumHashCodeImpl",
            MethodType.methodType(int.class, Class[].class, MethodHandle[][].class,
                MethodHandle[][].class, Object.class));
        yield MethodHandles.insertArguments(mh, 0,
            variantClasses, variantFieldGetters, variantTraitFuncs);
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

    // Find the trait function method on the module class by name.
    // Skip the generated equals(Object) override — match by expected param count.
    int expectedParamCount = switch (funcName) {
      case "equals" -> 2;
      case "toString" -> 1;
      case "hashCode" -> 1;
      case "serialize" -> 2;
      case "deserialize" -> 1;
      default -> -1;
    };
    java.lang.reflect.Method method = null;
    for (var m : moduleClass.getDeclaredMethods()) {
      if (m.getName().equals(funcName)
          && (expectedParamCount == -1 || m.getParameterCount() == expectedParamCount)) {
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
      case "serialize" -> mh.asType(MethodType.methodType(Object.class, Object.class, Object.class));
      case "deserialize" -> mh.asType(MethodType.methodType(Object.class, Object.class));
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

  // --- Sum type impl methods ---

  private static int variantIndex(Class<?>[] variantClasses, Object value) {
    var clazz = value.getClass();
    for (int i = 0; i < variantClasses.length; i++) {
      if (variantClasses[i] == clazz) return i;
    }
    throw new IllegalArgumentException("Unknown variant class: " + clazz.getName());
  }

  public static boolean sumEqualsImpl(Class<?>[] variantClasses,
      MethodHandle[][] variantFieldGetters, MethodHandle[][] variantTraitEquals,
      Object a, Object b) throws Throwable {
    if (a == b) return true;
    if (a == null || b == null) return false;
    if (a.getClass() != b.getClass()) return false;

    int v = variantIndex(variantClasses, a);
    var getters = variantFieldGetters[v];
    var traits = variantTraitEquals[v];
    for (int i = 0; i < getters.length; i++) {
      if (!(boolean) traits[i].invokeExact(getters[i].invoke(a), getters[i].invoke(b))) {
        return false;
      }
    }
    return true;
  }

  public static String sumToStringImpl(Class<?>[] variantClasses, String[] variantNames,
      String[][] variantFieldNames, MethodHandle[][] variantFieldGetters,
      MethodHandle[][] variantTraitToString, Object value) throws Throwable {
    int v = variantIndex(variantClasses, value);
    var fieldNames = variantFieldNames[v];
    var getters = variantFieldGetters[v];
    var traits = variantTraitToString[v];

    if (fieldNames.length == 0) {
      // Singleton variant
      return variantNames[v];
    }

    var sb = new StringBuilder(variantNames[v]);
    sb.append("(");
    for (int i = 0; i < getters.length; i++) {
      if (i > 0) sb.append(", ");
      sb.append((String) traits[i].invokeExact(getters[i].invoke(value)));
    }
    sb.append(")");
    return sb.toString();
  }

  public static int sumHashCodeImpl(Class<?>[] variantClasses,
      MethodHandle[][] variantFieldGetters, MethodHandle[][] variantTraitHash,
      Object value) throws Throwable {
    int v = variantIndex(variantClasses, value);
    var getters = variantFieldGetters[v];
    var traits = variantTraitHash[v];

    // Mix in variant ordinal so different variants with same field values hash differently
    int result = v;
    for (int i = 0; i < getters.length; i++) {
      result = result * 31 + (int) traits[i].invokeExact(getters[i].invoke(value));
    }
    return result;
  }

  // --- Serialize impl methods ---

  /**
   * Serialize a struct value by calling {@code serializer.structValue(name, numFields, body)}.
   * <p>
   * The body callback iterates each field, constructing a closure per field that calls the
   * provider module's serialize function. The closure is passed to {@code ss.field(name, closure)}.
   * <p>
   * All call sites (combined GET+CALL for structValue and field) are created at link time
   * in the bootstrap and passed in as pre-resolved handles.
   */
  public static Object serializeStructImpl(String structName, String[] fieldNames,
      MethodHandle[] fieldGetters, MethodHandle[] traitSerialize,
      MethodHandle callStructValue, MethodHandle callField,
      Object value, Object serializer) throws Throwable {
    // Build the body callback that receives a StructSerializer and serializes each field
    var bodyMH = IMPL_LOOKUP.findStatic(DeriveDispatch.class, "serializeStructBody",
        MethodType.methodType(Object.class, String[].class, MethodHandle[].class,
            MethodHandle[].class, MethodHandle.class,
            Object.class, Object.class, Object.class));
    var boundBody = MethodHandles.insertArguments(bodyMH, 0, fieldNames, fieldGetters,
        traitSerialize,
        callField, value, serializer);
    var bodyFunc = Func.anon(boundBody, new Object[0]);

    return callStructValue.invoke(serializer, structName, fieldNames.length, bodyFunc);
  }

  public static MethodHandle serializeStructMh(String structName, String[] fieldNames,
      MethodHandle[] fieldGetters, MethodHandle[] traitSerialize,
      MethodHandle callStructValue, MethodHandle callField,
      Object value, Object serializer) throws Throwable {
    // Build the body callback that receives a StructSerializer and serializes each field
    var bodyMH = IMPL_LOOKUP.findStatic(DeriveDispatch.class, "serializeStructBody",
        MethodType.methodType(Object.class, String[].class, MethodHandle[].class,
            MethodHandle[].class, MethodHandle.class,
            Object.class, Object.class, Object.class));
    var boundBody = MethodHandles.insertArguments(bodyMH, 0, fieldNames, fieldGetters,
        traitSerialize,
        callField, value, serializer);
    var bodyFunc = Func.anon(boundBody, new Object[0]);

    return MethodHandles.insertArguments(callStructValue, 0, serializer, structName,
        fieldNames.length, bodyFunc);
//    return callStructValue.invoke(serializer, structName, fieldNames.length, bodyFunc);
  }

  /**
   * Body callback for struct serialization. Called with a StructSerializer, iterates fields
   * and passes each as a closure to {@code ss.field(name, serializeClosure)}.
   * <p>
   * Uses pre-resolved combined GET+CALL handle for {@code field} dispatch.
   */
  public static Object serializeStructBody(String[] fieldNames, MethodHandle[] fieldGetters,
      MethodHandle[] traitSerialize, MethodHandle callField,
      Object value, Object serializer, Object ss) throws Throwable {
    for (int i = 0; i < fieldNames.length; i++) {
      // Build a closure that calls provider.serialize(fieldValue, serializer) when invoked
      var fieldValue = fieldGetters[i].invoke(value);
      var closureMH = IMPL_LOOKUP.findStatic(DeriveDispatch.class, "serializeFieldClosure",
          MethodType.methodType(Object.class, MethodHandle.class, Object.class, Object.class));
      var boundClosure = MethodHandles.insertArguments(closureMH, 0,
          traitSerialize[i], fieldValue, serializer);
      var closureFunc = Func.anon(boundClosure, new Object[0]);

      callField.invoke(ss, fieldNames[i], closureFunc);
    }
    return null;
  }

  /**
   * Closure that serializes a single field value using the provider module's serialize function.
   * Called by the format adapter when it's ready to serialize this field's value.
   */
  public static Object serializeFieldClosure(MethodHandle traitSerialize,
      Object fieldValue, Object serializer) throws Throwable {
    return traitSerialize.invoke(fieldValue, serializer);
  }

  // ── Deserialize struct ──

  /**
   * Top-level deserialize implementation for structs. Calls
   * {@code deserializer.structValue(name, numFields, body)} where body is a closure
   * that deserializes each field and constructs the struct.
   */
  public static Object deserializeStructImpl(String structName, String[] fieldNames,
      MethodHandle[] traitDeserialize, MethodHandle ctorHandle, MethodHandle callStructValue,
      MethodHandle okCtor, Class<?> okClass,
      Object deserializer) throws Throwable {
    var bodyMH = IMPL_LOOKUP.findStatic(DeriveDispatch.class, "deserializeStructBody",
        MethodType.methodType(Object.class, String[].class, MethodHandle[].class,
            MethodHandle.class, MethodHandle.class, Class.class, Object.class));
    var boundBody = MethodHandles.insertArguments(bodyMH, 0, fieldNames, traitDeserialize,
        ctorHandle, okCtor, okClass, deserializer);
    var bodyFunc = Func.anon(boundBody, new Object[0]);

    // callStructValue: (receiver, name, numFields, body) -> Result
    return callStructValue.invoke(deserializer, structName, fieldNames.length, bodyFunc);
  }

  /**
   * Body callback for struct deserialization. Deserializes each field using the provider's
   * deserialize function, then constructs the struct via the constructor handle.
   * <p>
   * Each provider.deserialize(deserializer) returns Result.T[FieldType, E].
   * We unwrap the Ok value; if any field returns Err, propagate it immediately.
   */
  public static Object deserializeStructBody(String[] fieldNames,
      MethodHandle[] traitDeserialize, MethodHandle ctorHandle,
      MethodHandle okCtor, Class<?> okClass,
      Object deserializer) throws Throwable {
    var fieldValues = new Object[fieldNames.length];
    for (int i = 0; i < fieldNames.length; i++) {
      // provider.deserialize(deserializer) -> Result.T[FieldType, E]
      var result = traitDeserialize[i].invoke(deserializer);
      if (!okClass.isInstance(result)) {
        return result; // propagate the Err variant
      }
      // Unwrap Ok._0
      fieldValues[i] = okClass.getField("_0").get(result);
    }
    // Construct the struct: new Person(name, age, ...)
    var struct = ctorHandle.invokeWithArguments(fieldValues);
    // Wrap in Ok
    return okCtor.invoke(struct);
  }
}
