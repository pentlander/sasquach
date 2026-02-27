# Method Dispatch

How function/method calls are resolved and invoked at runtime via dynalink and `invokedynamic`.

## Overview

Sasquach compiles function calls to two `invokedynamic` instructions:
1. **GET** — resolve the function by name from a struct/module, producing a `Func` object
2. **CALL** — invoke the `Func` with arguments

Both go through `StructDispatch.bootstrapMember`, which delegates to a `DynamicLinker` composed of:
- **`StructLinker`** (prioritized) — handles struct field access, struct initialization, and Func dispatch
- **`BeansLinker`** (default fallback) — standard dynalink linker for Java objects, handles method/property lookup on classes

`StructLinker` also implements `GuardingTypeConverterFactory` to convert `Object → Func` when needed.

## Func Types

`Func` is a sealed interface with two variants:

- **`AnonFunc(MethodHandle inner)`** — anonymous closures. The `MethodHandle` is self-contained with captures already baked in via `MethodHandles.insertArguments`. Created by `FuncBootstrap.bootstrapFuncInit`.

- **`NamedFunc(Object inner)`** — module/struct method references. The `inner` is a dynalink `SimpleDynamicMethod` (a callable wrapper around a Java method). Created by `StructLinker.convertToType` wrapping the result of a `GET:METHOD` lookup.

## Bytecode Shape

For a call like `Foo.bar(arg1, arg2)` where `Foo` is a module:

```
getstatic     Foo.INSTANCE                              // push module singleton
dup                                                      // [Foo, Foo]
invokedynamic GET:PROPERTY|METHOD:bar (StructBase)→Func  // [Foo, Func]
swap                                                     // [Func, Foo]
<push arg1, arg2>
invokedynamic CALL (Func, Object, Arg1, Arg2)→ReturnType
```

For a call like `myStruct.bar(arg1)` where `myStruct` is a literal struct with a function field:

```
<load myStruct>
dup                                                      // [struct, struct]
invokedynamic GET:PROPERTY|METHOD:bar (StructBase)→Func  // [struct, Func]
swap                                                     // [Func, struct]
<push arg1>
invokedynamic CALL (Func, Object, Arg1)→ReturnType
```

## GET:PROPERTY|METHOD Resolution

The GET `invokedynamic` uses both `PROPERTY` and `METHOD` namespaces (for function-typed fields) or just `PROPERTY` (for data fields). Dynalink tries them in order:

### Case 1: Struct with a function field (e.g., literal struct `{ bar = fn() -> ... }`)

1. **PROPERTY** namespace succeeds — `BeansLinker` finds a field named `bar` on the struct class
2. Field value is already a `Func.AnonFunc` (closures compile to `Func` objects stored as fields)
3. Call site return type is `Func`, field type is `Func` — no type conversion needed
4. Result: the `AnonFunc` is on the stack

### Case 2: Module with a named function (e.g., `Foo { bar = fn(): String -> "hello" }`)

Module functions compile to **instance methods** on the module class, not fields. There is no `bar` field.

1. **PROPERTY** namespace fails — no field named `bar`
2. **METHOD** namespace succeeds — `BeansLinker` finds the method `bar()` on the class, returns a `SimpleDynamicMethod` (dynalink's callable method wrapper) as `Object`
3. Call site return type is `Func`, but the handle returns `Object` — type mismatch triggers `StructLinker.convertToType(Object → Func)`
4. The type converter applies `Func.named(simpleDynamicMethod)`, producing a `NamedFunc`
5. Result: `NamedFunc(SimpleDynamicMethod)` is on the stack

## CALL Resolution

The CALL `invokedynamic` dispatches on the `Func` variant:

### AnonFunc

```java
case AnonFunc(var inner) -> new GuardedInvocation(
    MethodHandles.dropArguments(inner, 0, Func.class, Object.class),
    Guards.getIdentityGuard(func));
```

The inner `MethodHandle` is invoked directly. The first two args (`Func` and target `Object`) are dropped — they're only needed for dispatch, not for the actual call. Guard: identity check on the specific `Func` instance (since different `AnonFunc` instances have different captured method handles).

### NamedFunc

```java
case NamedFunc(var inner) -> {
    args[0] = inner;  // replace Func with the SimpleDynamicMethod
    var guardedInvocation = linkerServices.getGuardedInvocation(
        StructLinkRequest.from(req.replaceArguments(callSiteDesc, args), false));
    // ...
}
```

1. Replace `args[0]` (the `Func`) with `inner` (the `SimpleDynamicMethod`)
2. Re-enter the linker with `shouldHandle=false` — `StructLinker` skips it
3. `BeansLinker` picks it up — it natively knows how to CALL a `SimpleDynamicMethod` (that's dynalink's own callable type)
4. Guard: `namedFuncEquals` check on both the `Func` and the target object

## Java-side dispatch (derive bootstraps)

Derive bootstraps (equals, toString, hashCode, serialize) need to call struct methods from Java code. There are three resolver methods on `StructDispatch`:

- **`resolveStructGetter(name)`** — returns `(Object) → Object`. No type conversion. Used for reading data fields.
- **`resolveStructFunc(name)`** — returns `(Object) → Func`. Triggers `convertToType`, so module methods get wrapped in `NamedFunc`. Same as the bytecode GET path.
- **`resolveCallInvoker(arity)`** — returns `(Func, Object, Object...) → Object`. A CALL site that dispatches through the linker, handling both `AnonFunc` and `NamedFunc`.

The pattern is: create the call sites once in the bootstrap method (link time), then pass the resolved `MethodHandle`s into the impl method. This mirrors how `invokedynamic` works — bootstrap creates the site once, the JVM reuses it. Do NOT create throwaway call sites per invocation.

Example from serialize derive:
```java
// In bootstrap (link time):
var getStructValue = StructDispatch.resolveStructFunc("structValue");
var callStructValue = StructDispatch.resolveCallInvoker(3);
// Bind into impl via insertArguments...

// In impl (runtime):
var func = (Func) getStructValue.invoke(serializer);
return callStructValue.invoke(func, serializer, name, numFields, body);
```

### Type converter and double-wrapping

`Func.toFunc(Object)` is used by the type converter instead of `Func.named(Object)`. This prevents double-wrapping: if a `Func` passes through an `Object`-typed slot and then gets converted back to `Func`, `toFunc` returns it as-is rather than wrapping an `AnonFunc` inside a `NamedFunc`. This happens when a CALL site has `Object` parameter types but the inner handle expects `Func` — dynalink applies the type converter on the argument.

## Guard Semantics

Dynalink uses `ChainedCallSite` which supports relinking when guards fail. This handles polymorphic dispatch — if a call site sees different struct types across invocations, each type gets its own linked path with a type guard.

- **AnonFunc**: identity guard on the `Func` instance
- **NamedFunc**: `namedFuncEquals` guard checking both the `Func` and target match
- **Struct field access**: class guard on the receiver type
