# SAM (Single Abstract Method) Conversion

## Goal
Allow Sasquach anonymous closures (`fn(args) -> body`) to be passed to Java methods that expect a functional interface (SAM type). This unblocks Java interop with callback-based APIs like `HttpHandler`, `Runnable`, `Callable`, `Supplier`, etc.

## Scope
**In scope:** Anonymous closures passed to foreign method calls.
**Out of scope (v1):** Named function references as SAM args (requires name resolution changes to support first-class function values — see Future Work), SAM conversion outside foreign calls (e.g., storing a closure in a variable typed as a SAM), abstract classes with a single abstract method.

---

## 1. SAM Detection Utility

**File:** `src/main/java/com/pentlander/sasquach/type/Types.java`

Add a method that determines if a `Class<?>` is a SAM interface and returns the single abstract method:

```java
public static Optional<java.lang.reflect.Method> findSamMethod(Class<?> clazz)
```

Logic:
- Return empty if `clazz` is not an interface
- Collect all `abstract` methods, excluding those that override `Object` methods (`equals`, `hashCode`, `toString`)
- Return the method if exactly one remains, otherwise empty

This is the same logic the JVM uses for `LambdaMetafactory` eligibility.

---

## 2. Type Resolution — Assignability

**File:** `src/main/java/com/pentlander/sasquach/type/Types.java`

Modify `classIsAssignable(ClassType dest, Type source)`. Currently, when `source` is a `FunctionType`, it falls through to `return dest.typeClass().equals(Object.class)`. Add a check before that fallthrough:

```java
// existing code handles ClassType source and BuiltinType source...

// New: FunctionType source → SAM ClassType dest
if (source instanceof FunctionType ft) {
    return findSamMethod(dest.typeClass())
        .map(sam -> sam.getParameterCount() == ft.parameterTypes().size())
        .orElse(false);
}

return dest.typeClass().equals(Object.class);
```

This is a loose arity check — enough for overload selection in `argsMatchParamTypes`. Detailed type checking happens in step 3.

---

## 3. Type Resolution — Foreign Function Call Handling

**File:** `src/main/java/com/pentlander/sasquach/type/MemberScopedTypeResolver.java`

In `resolveForeignFunctionCall`, after the matching overload is found via `argsMatchParamTypes`, the code calls `checkFuncArgTypes(name, args, checkParamTypes, range)` which does `check(argExpr, paramType)` per arg.

The problem: `check(fnExpr, ClassType(Supplier.class))` won't type-check a closure against a `ClassType`. We need to intercept SAM args and convert the param type.

Replace the `checkFuncArgTypes(...)` call (around line 897) with a SAM-aware loop. Do **not** modify `checkFuncArgTypes` itself — it's shared by non-foreign call sites (`resolveMemberFunctionCall`, `Recur`) that don't need SAM logic.

The replacement loop:

- Iterate through the arg/param pairs (same as `checkFuncArgTypes` but inline)
- For each pair where the arg expression is a `Function` (closure literal) and `paramType instanceof ClassType ct` and `findSamMethod(ct.typeClass())` is present:
  1. Convert the SAM method signature to a `FunctionType` using `samMethodToFunctionType` (respecting the generic type args from the `ClassType`)
  2. Call `check(argExpr, samFunctionType)` instead of `check(argExpr, classType)`
  3. Wrap the resulting `TypedExpression` in a new `TSamConversion` node (see step 4)
- For non-SAM args, call `check(argExpr, paramType)` as before

Note: the check uses the *source expression* type (`Function` AST node), not the inferred `FunctionType`, because `check` needs the untyped expression to unify parameter types against the expected SAM function type.

The SAM method's generic types need to be resolved through the `ClassType`'s type arguments. For example, `Supplier<String>` → SAM method `T get()` → resolve `T` to `String` → `FunctionType([], String)`.

Helper methods to add (in `MemberScopedTypeResolver`):

```java
private FunctionType samMethodToFunctionType(ClassType classType, Method samMethod) {
    // Map interface type params → concrete type args
    // Reuse existing TypeVariable instances from the ClassType (don't create new ones)
    // Convert each SAM param type and return type via javaTypeToType
    // Return new FunctionType(params, typeParams=[], returnType)
}

private static ClassDesc boxedClassDesc(ClassDesc desc) {
    // Box primitive ClassDescs (e.g., int → Integer) for the instantiated method type.
    // Generics can't hold primitives, so LambdaMetafactory's instantiatedMethodType
    // must use boxed types. Don't box void — LambdaMetafactory expects void → void.
}
```

**Important**: when building the `TypeVariable` map, reuse existing `TypeVariable` instances from the `ClassType`'s type arguments (created by `executableTypeParams`), rather than creating new ones. This ensures that unification during `check()` flows back to the type variables used by the foreign function call's return type.

---

## 4. New TAST Node — `TSamConversion`

**New file:** `src/main/java/com/pentlander/sasquach/tast/expression/TSamConversion.java`

```java
public record TSamConversion(
    TypedExpression function,              // The typed Sasquach closure (TFunction → Func at runtime)
    Class<?> samInterface,                 // Target SAM interface (e.g., Runnable.class)
    String samMethodName,                  // SAM method name (e.g., "run")
    MethodTypeDesc erasedSamMethodType,    // Erased SAM method signature (e.g., ()Object for Callable)
    MethodTypeDesc instantiatedSamMethodType, // Concrete SAM method signature (e.g., ()String)
    Type type,                             // The ClassType of the SAM interface (satisfies TypedNode.type())
    Range range
) implements TypedExpression {}
```

**Why two method type descriptors?** `LambdaMetafactory.metafactory` requires three type descriptors:
1. `samMethodType` — the **erased** signature from the raw `Method` (e.g., `()Object` for `Callable<V>.call()`)
2. `implMethod` — the implementation handle (our `exactInvoker`)
3. `instantiatedMethodType` — the **concrete** signature with resolved generics (e.g., `()String`)

The erased type is computed from `Method.getReturnType()`/`getParameterTypes()`. The instantiated type is computed from the resolved `FunctionType` with primitives boxed via `boxedClassDesc` (since generics can't hold primitives). Void is not boxed — `LambdaMetafactory` expects `void → void`.

**File:** `src/main/java/com/pentlander/sasquach/tast/expression/TypedExpression.java`

Add `TSamConversion` to the `permits` clause.

---

## 5. Runtime SAM Conversion

**New file:** `src/main/java/com/pentlander/sasquach/runtime/bootstrap/SamBootstrap.java`

A bootstrap method for `invokedynamic` that converts a `Func` to a SAM instance. The SAM interface and method details are bootstrap constants (fixed per call site). Only the `Func` value varies at runtime.

### Key Design Constraint

`LambdaMetafactory.metafactory` **generates a new class** each time it's called. It must only be called once per call site (in the bootstrap), not on every invocation. The bootstrap builds a MethodHandle chain that:
1. Extracts the `MethodHandle` from the `Func` (varies per invocation — different captures)
2. Passes it to a pre-built `LambdaMetafactory` adapter that captures the `MethodHandle` as an argument

This mirrors how javac compiles lambdas: `LambdaMetafactory` runs once at link time, and each invocation just instantiates the generated class with new captured values.

### MethodHandle Extraction

Since v1 only supports anonymous closures, the `Func` will always be an `AnonFunc`. The `inner()` field is already a self-contained `MethodHandle` with captures baked in via `MethodHandles.insertArguments`. The extractor adapts the handle to match the SAM method's erased signature via `asType`.

```java
// Called per invocation (but cheap — no class generation)
private static MethodHandle extractMethodHandle(Func func, MethodType samMethodType) {
    return switch (func) {
        case Func.AnonFunc(var mh) -> mh.asType(samMethodType);
        case Func.NamedFunc _ -> throw new UnsupportedOperationException(
            "Named function references as SAM args not yet supported");
    };
}
```

`asType` handles boxing differences between Sasquach's `Object`-based handles and the SAM's concrete types (e.g., `(Object)Object` → `(int)String`).

### Bootstrap Method

```java
public class SamBootstrap {
    // Bootstrap args (constants per call site):
    //   erasedSamMethodType: MethodType — the SAM method's erased signature
    //   instantiatedSamMethodType: MethodType — the concrete SAM method signature
    // invokedName: the SAM method name (e.g., "run", "get", "apply")
    // invokedType: (Func) -> samInterface
    public static CallSite bootstrap(Lookup lookup, String samMethodName,
            MethodType invokedType, MethodType erasedSamMethodType,
            MethodType instantiatedSamMethodType) throws Throwable {
        // Step 1: Create the SAM adapter class ONCE via LambdaMetafactory.
        // Use exactInvoker as the implementation — it delegates to whatever
        // MethodHandle is captured at instantiation time.
        var invoker = MethodHandles.exactInvoker(erasedSamMethodType);
        var samInterface = invokedType.returnType();
        var factory = LambdaMetafactory.metafactory(
            lookup, samMethodName,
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
}
```

Per-invocation cost is minimal: `extractMethodHandle` pulls the `MethodHandle` from `AnonFunc` and calls `asType` (a lightweight adapter), then the pre-built `LambdaMetafactory` class instantiates with the handle as a captured field.

### Void Return Type Handling

When a closure like `fn() -> print "hello"` is passed as a `Runnable`, the SAM method type is `()void`. Sasquach's `print` statement has a non-void type in the type system, but the `AnonFunc` `MethodHandle` will have return type `Object` (or similar). `asType` handles `Object` → `void` by discarding the return value, so this works without special-casing.

### Fallback

If `LambdaMetafactory` proves tricky with the `exactInvoker` approach, fall back to `Proxy.newProxyInstance` for correctness:

```java
var mh = extractMethodHandle(func, samMethodType);
return Proxy.newProxyInstance(
    samInterface.getClassLoader(),
    new Class<?>[]{ samInterface },
    (proxy, method, args) -> {
        if (method.getDeclaringClass() != Object.class) {
            return args == null ? mh.invoke() : mh.invokeWithArguments(args);
        }
        return switch (method.getName()) {
            case "toString" -> "SasquachFunc";
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> throw new UnsupportedOperationException();
        };
    });
```

---

## 6. Codegen

**File:** `src/main/java/com/pentlander/sasquach/backend/ExpressionGenerator.java`

Add a case to the `generate` switch:

```java
case TSamConversion sam -> {
    generate(sam.function());  // pushes Func onto stack
    // invokedynamic: (Func) -> samInterface
    cob.invokedynamic(SamBootstrap.bootstrapDesc(
        sam.samMethodName(), sam.samInterface(),
        sam.erasedSamMethodType(), sam.instantiatedSamMethodType()));
}
```

The `invokedynamic` instruction encodes the SAM interface, method name, erased method type, and instantiated method type as bootstrap constants. At runtime, the bootstrap extracts the `MethodHandle` from the `AnonFunc`, adapts it via `asType`, and wraps it via the pre-built `LambdaMetafactory` adapter class.

Also add `SamBootstrap.bootstrapDesc` — a static helper in `SamBootstrap` that creates the `DynamicCallSiteDesc` (same pattern as `FuncBootstrap.bootstrapFuncInit`).

---

## 7. Testing

**File:** `src/test/java/com/pentlander/sasquach/e2e/EndToEndTest.java` (or new `SamConversionTest.java`)

### Test cases

**1. `Runnable` — zero-arg void SAM:**
```
Main {
    use foreign java/lang/Thread,
    main = fn(): Boolean -> {
        let t = Thread#new(fn() -> { print "hello" })
        true
    }
}
```

**2. `Callable<T>` — zero-arg returning a value:**
```
Main {
    use foreign java/util/concurrent/Callable,
    use foreign java/util/concurrent/FutureTask,
    main = fn(): String -> {
        let task = FutureTask#new(fn(): String -> "result")
        FutureTask#run(task)
        FutureTask#get(task)
    }
}
```

**3. `Supplier<T>` — pass closure to `Optional.orElseGet`:**
```
Main {
    use foreign java/util/Optional,
    main = fn(): String -> {
        let opt = Optional#empty()
        Optional#orElseGet(opt, fn(): String -> "default")
    }
}
```

**4. Custom single-arg SAM** (uses a test helper `@FunctionalInterface` to avoid wildcard complications):
```
Main {
    use foreign com/pentlander/sasquach/e2e/SamConversionTest$StringTransform,
    main = fn(): String -> {
        StringTransform#apply(fn(s: String): String -> {
            let prefix = "hello "
            prefix
        })
    }
}
```

**5. Closure with captures — verify captures work through SAM conversion:**
```
Main {
    use foreign java/util/concurrent/Callable,
    use foreign java/util/concurrent/FutureTask,
    main = fn(): String -> {
        let x = "captured"
        let task = FutureTask#new(fn(): String -> x)
        FutureTask#run(task)
        FutureTask#get(task)
    }
}
```

**6. Error: arity mismatch** — `fn(a, b) -> ...` passed where `Supplier` expected → compile error.

**7. Error: non-SAM interface** — closure passed where a multi-method interface expected (uses a test helper with 2 abstract methods) → compile error.

---

## Files Changed (Summary)

| File | Change |
|------|--------|
| `Types.java` | Add `findSamMethod`, modify `classIsAssignable` |
| `MemberScopedTypeResolver.java` | Detect SAM args in `resolveForeignFunctionCall`, convert param type, wrap in `TSamConversion` |
| `TypedExpression.java` | Add `TSamConversion` to `permits` |
| **New:** `TSamConversion.java` | TAST node for SAM-converted args |
| **New:** `SamBootstrap.java` | Runtime `Func` → SAM conversion via `invokedynamic` bootstrap |
| `ExpressionGenerator.java` | Handle `TSamConversion` in `generate` |
| Tests | E2E tests for Runnable, Callable, Supplier, Function, captures, errors |

## Not Addressed (Future Work)

- **Wildcard type arguments in SAM parameters** — e.g., `Optional#map(opt, fn(n) -> ...)` where the Java method signature is `map(Function<? super T, ? extends U>)`. The `? super T` wildcard resolves to upper bound `Object` via `javaTypeToType`, losing the concrete `T` binding. This causes a type resolution failure. Fixing this requires either propagating wildcard bounds through SAM resolution or resolving type variables *before* wildcard erasure.
- **Primitive type arguments in generic foreign types** — e.g., `FutureTask<Int>` where `Int` resolves to `BuiltinType.INT` (primitive `int`). The `ClassType(FutureTask.class, [BuiltinType.INT])` fails during bytecode generation because `int` can't be encoded as a `ClassEntry`. This is a pre-existing limitation of foreign generic type resolution, not specific to SAM conversion.
- **Named function references as SAM args** — e.g., `FutureTask#new(compute)` where `compute` is a module function. Requires name resolution changes: currently, module functions can only be *called* (with parens), not passed as first-class values. `MemberScopedNameResolver.resolve(VarReference)` would need a new resolution path for sibling functions in the current module, plus type resolution and codegen changes.
- **SAM conversion outside foreign calls** — e.g., storing a closure in a variable typed as a SAM. Not needed for the HTTP use case.
- **Abstract classes with single abstract method** — only interfaces for now.
