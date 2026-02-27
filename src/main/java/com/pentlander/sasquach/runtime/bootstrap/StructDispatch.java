package com.pentlander.sasquach.runtime.bootstrap;

import static com.pentlander.sasquach.runtime.bootstrap.Bootstrap.bootstrapMethodTypeDesc;
import static com.pentlander.sasquach.runtime.bootstrap.Bootstrap.methodHandleDesc;

import com.pentlander.sasquach.runtime.bootstrap.StructLinker.StructCallSiteDesc;
import com.pentlander.sasquach.runtime.bootstrap.StructLinker.StructOperation;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodHandles.Lookup;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import jdk.dynalink.DynamicLinker;
import jdk.dynalink.DynamicLinkerFactory;
import jdk.dynalink.Operation;
import jdk.dynalink.StandardNamespace;
import jdk.dynalink.StandardOperation;
import jdk.dynalink.support.ChainedCallSite;

/**
 * Class that handle dynamic dispatch on structs via invokedynamic.
 */
public final class StructDispatch {
  private static final MethodTypeDesc MTD_BOOTSTRAP = Bootstrap.bootstrapMethodTypeDesc(Object[].class);

  public static final DirectMethodHandleDesc MHD_BOOTSTRAP_MEMBER = methodHandleDesc(
      StructDispatch.class,
      "bootstrapMember",
      MTD_BOOTSTRAP);

  private static final MethodTypeDesc MTD_BOOTSTRAP_SPREAD = bootstrapMethodTypeDesc(Object[].class);
  public static final DirectMethodHandleDesc MHD_BOOTSTRAP_SPREAD = methodHandleDesc(
      StructDispatch.class,
      "bootstrapSpread",
      MTD_BOOTSTRAP_SPREAD);

  private static final DynamicLinker DYNAMIC_LINKER;

  static {
    var linkerFactory = new DynamicLinkerFactory();
    linkerFactory.setPrioritizedLinkers(new StructLinker());
    DYNAMIC_LINKER = linkerFactory.createLinker();
  }

  private static Operation parseOperation(String name) {
    return parseOperation(StandardOperation.class, name);
  }

  private static Operation parseSasquachOperation(String name) {
    return parseOperation(StructOperation.class, name);
  }

  private static <T extends Enum<T> & Operation> Operation parseOperation(Class<T> clazz, String name) {
    var parts = name.split(":");
    if (parts.length > 3) {
      throw new IllegalArgumentException("Bad operation " + name);
    }
    Operation op = Enum.valueOf(clazz, parts[0]);
    if (parts.length > 1) {
      var namespaces = Arrays.stream(parts[1].split("\\|"))
          .map(StandardNamespace::valueOf)
          .toArray(StandardNamespace[]::new);
      op = op.withNamespaces(namespaces);
    }
    if (parts.length > 2) {
      var opName = parts[2];
      op = op.named(opName);
    }
    return op;
  }

  public static CallSite bootstrapMember(Lookup caller, String invokedName, MethodType invokedType, Object... values) {
    return DYNAMIC_LINKER.link(new ChainedCallSite(new StructCallSiteDesc(caller,
        parseOperation(invokedName),
        invokedType,
        values)));
  }

  /**
   * Resolve a struct field getter to a {@link MethodHandle} via dynalink.
   * The returned handle takes {@code (Object) -> Object} — it retrieves the named field value.
   * Used by derive bootstraps for data field access (equals, toString, hashCode).
   *
   * @param fieldName the struct field name
   * @return a MethodHandle that gets the field value via dynalink
   */
  public static MethodHandle resolveStructGetter(String fieldName) {
    var operationName = "GET:PROPERTY|METHOD:" + fieldName;
    var callSite = bootstrapMember(
        MethodHandles.publicLookup(),
        operationName,
        MethodType.methodType(Object.class, Object.class));
    return callSite.dynamicInvoker();
  }

  /**
   * Resolve a struct function field or module method as a {@link Func} via dynalink.
   * The return type is {@link Func}, which triggers {@link StructLinker}'s type converter:
   * <ul>
   *   <li>Struct function fields (already {@code AnonFunc}) are returned as-is</li>
   *   <li>Module methods ({@code SimpleDynamicMethod}) are wrapped in {@code NamedFunc}</li>
   * </ul>
   *
   * @param fieldName the function field or method name
   * @return a MethodHandle that resolves the function via dynalink {@code (Object) -> Func}
   */
  public static MethodHandle resolveStructFunc(String fieldName) {
    var operationName = "GET:PROPERTY|METHOD:" + fieldName;
    var callSite = bootstrapMember(
        MethodHandles.publicLookup(),
        operationName,
        MethodType.methodType(Func.class, Object.class));
    return callSite.dynamicInvoker();
  }

  /**
   * Resolve a combined GET + CALL handle for a struct method.
   * The returned handle takes {@code (Object receiver, Object... args) -> Object}:
   * <ol>
   *   <li>GET the named function from the receiver as a {@link Func}</li>
   *   <li>CALL the Func with the receiver and args</li>
   * </ol>
   * Both call sites are created once and composed via {@link MethodHandles#foldArguments}
   * and {@link MethodHandles#permuteArguments}.
   *
   * @param methodName the method/field name
   * @param arity number of user arguments (excluding receiver)
   * @return a MethodHandle for combined GET + CALL dispatch
   */
  public static MethodHandle resolveStructCall(String methodName, int arity) {
    var get = resolveStructFunc(methodName); // (Object) -> Func

    var callParamTypes = new Class<?>[arity + 2];
    Arrays.fill(callParamTypes, Object.class);
    callParamTypes[0] = Func.class;
    var callType = MethodType.methodType(Object.class, callParamTypes);
    var call = bootstrapMember(MethodHandles.lookup(), StandardOperation.CALL.toString(), callType)
        .dynamicInvoker(); // (Func, Object, Object...) -> Object

    // fold at pos=0: GET consumes arg[0] (receiver), result feeds into CALL param 0 (Func)
    // combined: (Object_get_receiver, Object_call_receiver, Object_arg...) -> Object
    var combined = MethodHandles.foldArguments(call, 0, get);

    // foldArguments shares the combiner's args with the adapter. Combined type:
    // (Object_receiver, Object_arg0, ..., Object_argN-1) -> Object
    // where Object_receiver goes to both GET and CALL (as receiver).
    // The fold already deduplicates the receiver — no permuteArguments needed.
    return combined;
  }

  // The invoked type should be (FieldArgType0, FieldArgType1, ..., SpreadStructType0, SpreadStructType1, ...) -> NewStructType
  // This lets us avoid needing to pass in the output struct type in. We do still need to pass in
  // the names of the fields in the order they are assigned
  public static CallSite bootstrapSpread(Lookup caller, String invokedName, MethodType invokedType,
      Object... fieldNames) {
    return DYNAMIC_LINKER.link(new ChainedCallSite(new StructCallSiteDesc(caller,
        StructOperation.STRUCT_INIT,
        invokedType,
        fieldNames)));
  }

}
