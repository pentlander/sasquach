package com.pentlander.sasquach.runtime.bootstrap;

import static com.pentlander.sasquach.runtime.bootstrap.Bootstrap.bootstrapMethodTypeDesc;
import static com.pentlander.sasquach.runtime.bootstrap.Bootstrap.methodHandleDesc;

import java.lang.constant.ClassDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.LambdaMetafactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodHandles.Lookup;
import java.lang.invoke.MethodType;

/**
 * Bootstrap for SAM conversion: converts a Sasquach {@link Func} into a SAM interface instance
 * via {@link LambdaMetafactory}. The metafactory is called once at link time (in the bootstrap);
 * per-invocation cost is just extracting the {@link MethodHandle} from the {@link Func} and
 * instantiating the pre-built adapter class.
 */
public final class SamBootstrap {
  /** Bootstrap method type: (Lookup, String, MethodType, MethodType, MethodType) -> CallSite */
  private static final MethodTypeDesc MTD_BOOTSTRAP =
      bootstrapMethodTypeDesc(MethodType.class, MethodType.class);

  public static final DirectMethodHandleDesc MHD_BOOTSTRAP = methodHandleDesc(
      SamBootstrap.class,
      "bootstrap",
      MTD_BOOTSTRAP);

  /**
   * Create a {@link DynamicCallSiteDesc} for a SAM conversion call site.
   *
   * @param samMethodName          the SAM method name (e.g., "run", "get", "apply")
   * @param samInterface           the target SAM interface class
   * @param erasedSamMethodType    the erased SAM method signature (e.g., ()Object for Callable)
   * @param instantiatedSamMethodType the concrete SAM method signature (e.g., ()String)
   * @return descriptor for the invokedynamic instruction
   */
  public static DynamicCallSiteDesc bootstrapDesc(String samMethodName,
      Class<?> samInterface, MethodTypeDesc erasedSamMethodType,
      MethodTypeDesc instantiatedSamMethodType) {
    // invokedType: (Func) -> SamInterface
    var invokedType = MethodTypeDesc.of(
        samInterface.describeConstable().orElseThrow(),
        Func.CD);
    return DynamicCallSiteDesc.of(MHD_BOOTSTRAP, samMethodName, invokedType,
        erasedSamMethodType, instantiatedSamMethodType);
  }

  /**
   * Bootstrap method called once per call site by the JVM.
   * <p>
   * Creates a SAM adapter class via {@link LambdaMetafactory} that captures a {@link MethodHandle}
   * and delegates the SAM method to it. The call site target chains:
   * {@code (Func) -> extractMH+asType -> (MethodHandle) -> SamInterface}
   *
   * @param erasedSamMethodType       the erased SAM method signature
   * @param instantiatedSamMethodType the concrete (type-arg-resolved) SAM method signature
   */
  public static CallSite bootstrap(Lookup lookup, String samMethodName,
      MethodType invokedType, MethodType erasedSamMethodType,
      MethodType instantiatedSamMethodType) throws Throwable {
    // Step 1: Create the SAM adapter class ONCE via LambdaMetafactory.
    // Use exactInvoker as the implementation — it delegates to whatever
    // MethodHandle is captured at instantiation time.
    // The invoker must match the erased type since that's what the interface method uses.
    var invoker = MethodHandles.exactInvoker(erasedSamMethodType);
    var samInterface = invokedType.returnType();
    var factory = LambdaMetafactory.metafactory(
        lookup,
        samMethodName,
        // invokedType: (MethodHandle) -> SamInterface — captures the MH
        MethodType.methodType(samInterface, MethodHandle.class),
        erasedSamMethodType,       // SAM method's erased signature
        invoker,                   // implementation: MethodHandle.invoke(args...)
        instantiatedSamMethodType  // concrete method type for bridge methods
    );
    // factory.getTarget() :: (MethodHandle) -> SamInterface

    // Step 2: Chain with extractor: (Func) -> extractMH+asType -> (MethodHandle) -> SamInterface
    var extractorMT = MethodType.methodType(MethodHandle.class, Func.class, MethodType.class);
    var extractor = lookup.findStatic(SamBootstrap.class, "extractMethodHandle", extractorMT);
    // The extractor adapts the Func's MH to the erased type so it matches exactInvoker
    extractor = MethodHandles.insertArguments(extractor, 1, erasedSamMethodType);
    // extractor :: (Func) -> MethodHandle

    var target = MethodHandles.filterArguments(factory.getTarget(), 0, extractor);
    // target :: (Func) -> SamInterface
    return new ConstantCallSite(target.asType(invokedType));
  }

  /**
   * Extract a {@link MethodHandle} from a {@link Func} and adapt it to the erased SAM method type.
   * Called per invocation (but cheap — no class generation).
   */
  public static MethodHandle extractMethodHandle(Func func, MethodType erasedSamMethodType) {
    return switch (func) {
      case Func.AnonFunc(var mh) -> mh.asType(erasedSamMethodType);
      case Func.NamedFunc _ -> throw new UnsupportedOperationException(
          "Named function references as SAM args not yet supported");
    };
  }
}
