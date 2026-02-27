# Plan: Serialize Derive

## Overview

Add `..Serialize.derive[T]()` for struct and sum types. Uses the existing derive infrastructure (DeriveDispatch bootstrap, provider modules, DeriveTarget). The key difference from equals/toString/hashCode: the impl method calls methods on struct-typed arguments (the serializer) via dynalink, and constructs callback functions as `Func.AnonFunc`.

## Status

**Steps 1-7 DONE** — Basic struct serialization works with E2E tests. Steps 8-9 deferred.

## Step 1: Stdlib type definitions

Add to `std.sasq`:

```sasq
Serializer {
  use std/Result,
  use std/Serialize,

  type StructSerializer[E] = {
    field: fn[T](name: String, value: T, ser: Serialize.T[T]) -> Result.T[Void, E],
  },

  type T[E] = {
    bool: fn(value: Boolean) -> Result.T[Void, E],
    int: fn(value: Int) -> Result.T[Void, E],
    string: fn(value: String) -> Result.T[Void, E],
    struct: fn(name: String, numFields: Int,
               body: fn(ss: StructSerializer[E]) -> Result.T[Void, E]) -> Result.T[Void, E],
  },
}

Serialize {
  use std/Builtin,
  use std/Result,
  use std/Serializer,

  type T[A] = { serialize: fn[E](value: A, serializer: Serializer.T[E]) -> Result.T[Void, E], .. },
  derive = fn[A](): { serialize: fn[E](value: A, serializer: Serializer.T[E]) -> Result.T[Void, E] } -> Builtin.stub(),
}
```

`E` is the error type, polymorphic via rank-2 — determined by the concrete serializer passed at call time. Minimal set to start — only `bool`, `int`, `string`, `struct`. Add more as needed.

## Step 2: Primitive serialize in builtin modules

Add `serialize` to `Int`, `String`, `Boolean` in `std.sasq`:

```sasq
Int {
  serialize = fn[E](value: Int, serializer: Serializer.T[E]): Result.T[Void, E] ->
    serializer.int(value),
}

String {
  serialize = fn[E](value: String, serializer: Serializer.T[E]): Result.T[Void, E] ->
    serializer.string(value),
}

Boolean {
  serialize = fn[E](value: Boolean, serializer: Serializer.T[E]): Result.T[Void, E] ->
    serializer.bool(value),
}
```

These become the provider module implementations that the derive resolves.

## Step 3: Expose dynalink resolution as a utility

Add a method to `StructDispatch` that takes an operation name and method type, returns a `MethodHandle` via dynalink:

```java
public static MethodHandle resolveStructCall(String methodName, MethodType type) {
    var callSite = bootstrapMember(
        MethodHandles.publicLookup(),
        "GET:METHOD:" + methodName,
        type,
        new Object[0]);
    return callSite.dynamicInvoker();
}
```

This lets `DeriveDispatch` call struct methods without `invokedynamic` bytecode. Dynalink caches internally via `ChainedCallSite`, so repeated calls with the same receiver type are fast.

## Step 4: DeriveDispatch serialize bootstrap

Add to `DeriveDispatch`:

- `MHD_BOOTSTRAP_SERIALIZE` descriptor
- `bootstrapSerialize(Lookup, String, MethodType, Object[])` — parses bootstrap args, resolves field getters + provider serialize handles, binds impl method
- `serializeStructImpl(...)` — calls `serializer.struct(name, numFields, bodyFunc)` via dynalink
- `serializeStructBody(...)` — the callback that receives StructSerializer, iterates fields calling `ss.field(name, value, serializeFunc)` per field

### Struct impl method

```java
public static Object serializeStructImpl(
    String structName, String[] fieldNames,
    MethodHandle[] fieldGetters, MethodHandle[] traitSerialize,
    Object value, Object serializer) throws Throwable {

  // Resolve serializer.struct via dynalink — cached after first call
  var structCall = StructDispatch.resolveStructCall("struct",
      MethodType.methodType(Object.class, Object.class,
          String.class, int.class, Object.class));

  // Body callback: receives StructSerializer, serializes each field
  var bodyMH = LOOKUP.findStatic(DeriveDispatch.class, "serializeStructBody",
      MethodType.methodType(Object.class,
          String[].class, MethodHandle[].class, MethodHandle[].class,
          Object.class, Object.class, Object.class));
  var boundBody = MethodHandles.insertArguments(bodyMH, 0,
      fieldNames, fieldGetters, traitSerialize, value, serializer);
  var bodyFunc = Func.anon(boundBody, new Object[0]);

  return structCall.invoke(serializer, structName, fieldNames.length, bodyFunc);
}
```

### Body callback

```java
private static Object serializeStructBody(
    String[] fieldNames, MethodHandle[] fieldGetters, MethodHandle[] traitSerialize,
    Object value, Object serializer, Object ss) throws Throwable {

  // Resolve ss.field via dynalink — fn[T](name: String, value: T, ser: Serialize.T[T]) -> Result
  var fieldCall = StructDispatch.resolveStructCall("field",
      MethodType.methodType(Object.class, Object.class,
          String.class, Object.class, Object.class));

  for (int i = 0; i < fieldNames.length; i++) {
    var fieldValue = fieldGetters[i].invoke(value);
    // Pass raw field value + its provider module's serialize impl to the format adapter.
    // The format adapter calls ser.serialize(value, serializer) internally,
    // controlling when/how serialization happens (e.g. writing field name first).
    var result = fieldCall.invoke(ss, fieldNames[i], fieldValue, traitSerialize[i]);
    // TODO: check Result.isErr and early return
  }
  return null; // Result.Ok(())
}
```

## Step 5: Wire into existing derive detection

`detectDeriveSpread` already recognizes `..Serialize.derive[T]()` — the trait function name is `serialize`. `DeriveTarget.StructTarget` and `SumTarget` work as-is.

Changes needed:
- `ClassGenerator.generateDerivedFunction` dispatches to `DeriveDispatch.MHD_BOOTSTRAP_SERIALIZE` when the function name is `serialize`
- `resolveTraitFunc` in DeriveDispatch handles `serialize` — adapts provider module's method to `(Object value, Object serializer) -> Object result`

## Step 6: Test serializer in Sasquach

Write the test serializer as a Sasquach module in the E2E test source. It builds a string representation:

```sasq
TestSerializer {
  use std/Serializer,
  use std/Result,
  use std/Ref,
  use std/String,

  make = fn(): { serializer: Serializer.T[String], result: fn() -> String } -> {
    let buf = Ref.new("")
    let append = fn(s: String): Void -> Ref.map(buf, fn(b) -> String.concat(b, s))

    let ser = struct {
      bool = fn(value: Boolean): Result.T[Void, String] -> {
        append(Boolean.toString(value))
        Result.Ok({})
      },
      int = fn(value: Int): Result.T[Void, String] -> {
        append(Int.toString(value))
        Result.Ok({})
      },
      string = fn(value: String): Result.T[Void, String] -> {
        append("\"")
        append(value)
        append("\"")
        Result.Ok({})
      },
      struct = fn(name: String, numFields: Int,
                   body: fn(ss: Serializer.StructSerializer[String]) -> Result.T[Void, String])
                 : Result.T[Void, String] -> {
        append("{")
        let isFirst = Ref.new(true)
        let ss = struct {
          field = fn[T](name: String, value: T, ser: Serialize.T[T]): Result.T[Void, String] -> {
            if Ref.get(isFirst) { Ref.set(isFirst, false) } else { append(",") }
            append("\"")
            append(name)
            append("\":")
            ser.serialize(value, serializer)
          },
        }
        body(ss)
        append("}")
        Result.Ok({})
      },
    }
    struct { serializer = ser, result = fn() -> Ref.get(buf) }
  },
}
```

## Step 7: E2E tests

```java
@Test
void derive_serialize_struct() throws Exception {
    var clazz = compileWithStd("""
        TestSerializer { ... }

        Main {
          use std/Serialize,
          use std/Result,
          use main/TestSerializer,

          type Person = { name: String, age: Int },
          ..Serialize.derive[Person](),

          main = fn(): String -> {
            let p = Person { name = "Alice", age = 30 }
            let ts = TestSerializer.make()
            serialize(p, ts.serializer)
            ts.result()
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("{\"name\":\"Alice\",\"age\":30}");
}
```

## Step 8: Sum type serialize (deferred)

Extend with `bootstrapSerializeSum`. For each variant:
- Singleton → `serializer.unitVariant(typeName, variantName, index)`
- Single-field → `serializer.newtypeVariant(typeName, variantName, index, value, serFunc)`
- Multi-field → `serializer.structVariant(typeName, variantName, index, numFields, body)`

Requires adding variant methods to `Serializer.T`.

## Step 9: Deserialize (deferred)

Reversed — harder because it needs to construct struct instances. The bootstrap would need to call struct constructors via `StructDispatch.bootstrapSpread`. Defer until serialize is solid.

## Implementation notes (from actual work)

### Deviations from plan

1. **Unit type `()` instead of `Void`** — `Result.T[(), E]` not `Result.T[Void, E]`. `Void` maps to JVM `void` which can't be a type parameter. `()` is a zero-element tuple (a real empty struct object). Works as a type but not as a value expression — need `type Unit = ()` + `Unit()` as workaround.
2. **Full rank-2 error type** — `Serializer.T[E]` with polymorphic error type, `Serialize.T[A]` has `fn[E](value: A, serializer: Serializer.T[E]) -> Result.T[(), E]`. Works as designed.
3. **`struct` keyword conflict** — Renamed `Serializer.T.struct` to `structValue` since `struct` is a Sasquach keyword.
4. **Thunk-based field serialization** — `StructSerializer.field: fn(name: String, serializeField: fn() -> Void) -> Void`. The derive constructs a thunk per field instead of passing `Serialize.T[T]` (avoids circular type dependency between Serialize and Serializer modules).
5. **Row modifiers on Serializer types** — `Serializer.T` and `Serializer.StructSerializer` need `..` to use `StructBase.CD` as class descriptor, enabling structural subtyping at the JVM level.
6. **`resolveTraitFunc` param count matching** — The generated `equals(Object)` override (from `generateEquals`) clashes with the module's `equals(int, int)` method. Fixed by matching expected param count per trait name.
7. **`callStructMethod` direct Func dispatch** — Two-step dynalink (GET+CALL) had issues with `foldArguments` types and NamedFunc linking. Simplified to: get field via dynalink getter, then directly invoke Func.AnonFunc.inner or reflect on NamedFunc.inner.

### Bugs found/fixed along the way

- `TModuleStruct.derivedFunctions` was null in `MemberScopedTypeResolver.resolveStruct` for module structs — added `derivedFunctions(List.of())` to builder.
- `resolveTraitFunc` could find the wrong method (generated `equals(Object)` override instead of the user-defined `equals(int, int)`) when iteration order changed.

## Remaining work

- **Step 8**: Sum type serialize (deferred)
- **Step 9**: Deserialize (deferred)
- **Error handling**: Restore `Result.T[Void, E]` return types once Void-in-generic is fixed
- **Rank-2 error type**: Restore `Serializer.T[E]` parameterization
- **Caching**: `callStructMethod` creates fresh dynalink call sites per call — add caching for hot paths
