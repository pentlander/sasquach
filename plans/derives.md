# Plan: Module Derives

## Overview

Add a `derive` mechanism that automatically generates trait functions (Eq, ToString, Hash, etc.) for modules based on their type definitions. Uses the existing type system (row polymorphism + generics) for compile-time type computation and `invokedynamic` for runtime implementation.

**Key insight:** The compiler only needs to know what functions are added and their types. The actual implementation uses `invokedynamic` — the compiler passes full type info (field names, field types, defmod class names) as bootstrap args, so the bootstrap method constructs method handles directly with no runtime reflection. You only pay for what you use.

## Syntax

Derives use struct spread with comptime function calls — no new keyword needed:

```sasq
Person {
  type T = { name: String, age: Int },
  ..Eq.derive[T](),
  ..ToString.derive[T](),
}
```

`Eq.derive[T]()` is a comptime function call that returns a struct with the derived functions. `..` spreads those functions into the module. The compiler reads the return type to know what's added. At runtime, the functions use `invokedynamic`.

After derive, `Person.equals(a, b)` and `Person.toString(p)` are normal callable functions.

### Sum types

```sasq
Shape {
  type T = | Circle(Float) | Rect(Float, Float),
  ..Eq.derive[T](),
}
```

Same syntax. Runtime implementation uses match-based dispatch.

### Multiple derives

```sasq
Person {
  type T = { name: String, age: Int },
  ..Eq.derive[T](),
  ..ToString.derive[T](),
  ..Hash.derive[T](),
}
```

Each derive is an independent spread. Composable — no special "multi-derive" syntax needed.

### Why spread, not a keyword

A `derive Eq, ToString` keyword would add a special form for something struct spread already handles. The spread approach:
- **No new syntax** beyond `comptime` (which is needed anyway)
- **Composable** — any comptime function returning a struct can be spread
- **Uses existing type checking** — the compiler already knows how to type-check struct spreads
- **User-defined derives are free** — write a comptime function, spread the result

### Error messages

The compiler can detect the `..Module.derive[T]()` pattern at the call site and produce derive-specific errors without special syntax:
```
error: Cannot derive Eq for '{ name: String, photo: Bytes }':
       field 'photo' has type 'Bytes' — defining module 'Bytes' does not have
       'equals: fn(Bytes, Bytes) -> Boolean'
 5 │  ..Eq.derive[T](),
   ╰  ^^^^^^^^^^^^^^^^
```

This includes signature mismatches — if a module has the right function name but wrong types:
```
error: Cannot derive Eq for '{ name: String, score: Score }':
       field 'score' has type 'Score' — module 'Score' has
       'equals: fn(Score, Score) -> Int' but Eq requires
       'equals: fn(Score, Score) -> Boolean'
```

This is just special-cased error formatting — the type system reports a normal unification/assignability failure, and the error renderer recognizes the derive context.

## Derive function convention

Each derivable trait module exposes a `derive` member whose type signature tells the compiler what to add. The body uses comptime intrinsics from the `Comptime` module:

```sasq
Eq {
  use std/Comptime,

  type T[A] = { equals: fn(val1: A, val2: A) -> Boolean, .. },

  derive = comptime fn[A](): { equals: fn(A, A) -> Boolean } -> {
    // Validate all fields have Eq in their defmod
    Comptime.fields(A) |> forEach(fn(field) ->
      if !Comptime.hasFunc(Comptime.lookupModule(field.type), "equals") {
        Comptime.error("Cannot derive Eq: field '" ++ field.name ++ "' has no equals")
      }
    )
    struct {
      equals = fn(a: A, b: A): Boolean ->
        Comptime.fields(a)
        |> zip(Comptime.fields(b))
        |> reduce(true, fn(acc, fieldA, fieldB) ->
          acc && Comptime.lookupModule(fieldA).equals(fieldA, fieldB)
        )
    }
  },

  equals = fn[A](eq: T[A], val1: A, val2: A): Boolean -> eq.equals(val1, val2),
}

ToString {
  use std/Comptime,

  type T[A] = { toString: fn(val: A) -> String, .. },

  derive = comptime fn[A](): { toString: fn(A) -> String } -> {
    struct {
      toString = fn(val: A): String ->
        Comptime.fields(val)
        |> map(fn(name, value) -> name ++ ": " ++ Comptime.lookupModule(value).toString(value))
        |> join(", ")
        |> fn(s) -> "{ " ++ s ++ " }"
    }
  },

  toString = fn[A](module: T[A], val: A): String -> module.toString(val),
}

Hash {
  use std/Comptime,

  type T[A] = { hashCode: fn(val: A) -> Int, .. },

  derive = comptime fn[A](): { hashCode: fn(A) -> Int } -> {
    struct {
      hashCode = fn(val: A): Int ->
        Comptime.fields(val)
        |> reduce(1, fn(acc, name, value) ->
          acc * 31 + Comptime.lookupModule(value).hashCode(value)
        )
    }
  },
}
```

The `derive` member is a `comptime fn` with a real body using `Comptime` intrinsics. The type parameter `A` gets instantiated with the deriving module's type. Per-field trait dispatch happens via `Comptime.lookupModule(value)` — the compiler resolves each field type's defining module.

In **phase 1**, the compiler reads the return type and emits `invokedynamic` backed by bootstrap methods — the body exists but isn't evaluated yet. In **phase 2**, the compiler evaluates the body directly, making user-defined derives possible.

## Defining module (defmod)

The **defining module** (defmod) for a type is the module where the type is defined:
- `String` type → `String` module
- `Int` type → `Int` module
- `Person.T` type → `Person` module

Used for derive field validation: when processing `..Eq.derive[{ name: String, age: Int }]()`, the compiler checks each field type's defmod has the required function (`String` module has `equals`, `Int` module has `equals`).

### Future: broader search path

The defmod rule covers the common case. Later, the search path can be extended (e.g., explicitly imported instances, caller's scope). Forward-compatible — adding search locations doesn't break existing code.

## Compile-time behavior

When the compiler sees `..Eq.derive[T]()` on a module with `type T = { name: String, age: Int }`:

1. **Look up `Eq.derive`** in the imported modules
2. **Read its type**: `comptime fn[A](): { equals: fn(A, A) -> Boolean }`
3. **Instantiate** `A` with `T`: return type becomes `{ equals: fn(T, T) -> Boolean }`
4. **Validate field types**: For each field in `T`, look up the field type's module and check it satisfies the trait — not just function name, but full type signature. `Eq.T[String]` requires `equals: fn(String, String) -> Boolean`. If a module has `equals` with wrong arity or wrong types, that's a type mismatch error
5. **Merge** the return type's fields into the module via struct spread (existing logic)
6. **Emit**: Derived function backed by `invokedynamic`

## Runtime behavior

Derived functions use `invokedynamic`. The compiler passes all type information as bootstrap args — **no runtime reflection needed**. The bootstrap method constructs method handles directly.

### Bootstrap args

The compiler emits an `invokedynamic` call with:
- Field names (as `String[]`)
- Field type descriptors (as `ClassDesc[]`)
- Defmod class names (as `String[]`) — so the bootstrap can look up `equals`/`toString`/etc.
- The bootstrap method constructs a composed method handle at link time; subsequent calls go through the linked `CallSite` directly

### Bootstrap: `deriveEquals`

```java
public static CallSite deriveEquals(Lookup caller, String name, MethodType type,
                                     String[] fieldNames, ClassDesc[] fieldTypes,
                                     String[] defmodClasses) {
    // For each field:
    //   1. Build a method handle that extracts the field from the struct
    //   2. Look up defmod.equals via the defmod class name
    //   3. Compose: extract both fields → call equals → AND with accumulator
    // Return a ConstantCallSite with the composed handle
}
```

### Bootstrap: `deriveToString`

```java
public static CallSite deriveToString(Lookup caller, String name, MethodType type,
                                       String[] fieldNames, ClassDesc[] fieldTypes,
                                       String[] defmodClasses) {
    // For each field:
    //   1. Extract field value
    //   2. Look up defmod.toString
    //   3. Compose: "fieldName: " + defmod.toString(value)
    // Join with ", ", wrap in "{ ... }"
    // Return a ConstantCallSite
}
```

### StructBase advantage

Row-polymorphic structs already use `StructBase` at runtime, which stores fields as a map. The bootstrap method handles for field extraction use `StructBase.get(fieldName)`. For named struct types, the bootstrap can use the generated accessor methods directly.

### Sum type dispatch

For sum types, the bootstrap:
1. Checks if both values are the same variant (same runtime class)
2. If same variant, delegates to the variant's field comparison
3. If different variants, returns false (for Eq) or variant name (for ToString)

## `Comptime` module

A special module (`std/Comptime`) only available inside `comptime fn` bodies. Provides type introspection:

- `Comptime.fields(value)` / `Comptime.fields(Type)` — field name/type pairs
- `Comptime.lookupModule(value)` / `Comptime.lookupModule(Type)` — resolve the module for a type (defmod now, broader search later)
- `Comptime.typeName(value)` — type name as string
- `Comptime.variants(Type)` — variant info for sum types
- `Comptime.hasFunc(module, name)` — check if a module has a function
- `Comptime.error(msg)` — halt compilation with an error message

Using `Comptime` outside a `comptime fn` is a compile error.

## Implementation phases

### Phase 1: `comptime` functions + derive infrastructure

**Parser:**
- Add `comptime` as a keyword
- `comptime fn[A](): ReturnType -> body` parses as a function marked comptime
- No new derive-specific syntax — uses existing struct spread

**Name resolution:**
- Comptime function calls resolved normally
- The spread `..Eq.derive[T]()` is already handled as struct spread + function call

**Type resolution:**
- Comptime function calls: read the return type, instantiate type parameters
- `Eq.derive[{ name: String, age: Int }]()` → return type `{ equals: fn(...) -> Boolean }`
- Struct spread merges the return type's fields into the module (existing logic)
- Validate field types: for each field in `T`, check defmod has the required function

**Codegen:**
- Comptime functions that return structs with functions: emit the function bodies
- For derive specifically, function bodies use `invokedynamic`
- Bootstrap methods in `com.pentlander.sasquach.runtime.bootstrap.DeriveDispatch`
- Bootstrap args: field names, field types, defmod class names — no reflection

**Stdlib:**
- Add `derive` member to trait modules
- Body uses `Comptime` intrinsics (not evaluated in phase 1, but exists for phase 2)

**Hardcoded derives for phase 1:**

#### Eq
- **Produces:** `equals: fn(A, A) -> Boolean`
- **Struct:** pairwise field equality via defmod's `equals`, AND results
- **Sum type:** same variant check + delegate to variant field equality
- **Field requirement:** defmod has `equals: fn(F, F) -> Boolean`
- **Already in stdlib:** `Eq.T[A] = { equals: fn(A, A) -> Boolean, .. }`

#### ToString
- **Produces:** `toString: fn(A) -> String`
- **Struct:** `"{ name: Alice, age: 30 }"` — field names + defmod's `toString` per field
- **Sum type:** `"Circle(5)"` or `"Rect(3, 4)"` — variant name + field toString
- **Field requirement:** defmod has `toString: fn(F) -> String`
- **Already in stdlib:** `ToString.T[A] = { toString: fn(A) -> String, .. }`

#### Hash
- **Produces:** `hashCode: fn(A) -> Int`
- **Struct:** combine field hashes: `result = result * 31 + defmod.hashCode(field)`
- **Sum type:** variant ordinal mixed with variant field hashes
- **Field requirement:** defmod has `hashCode: fn(F) -> Int`
- **Already in stdlib:** `Hash.T[A] = { hashCode: fn(A) -> Int, .. }`

#### Compare
- **Produces:** `compare: fn(A, A) -> Compare.Ordering`
- **Struct:** lexicographic field comparison — compare first field, if Equal compare next, etc.
- **Sum type:** different variants → compare by ordinal. Same variant → compare fields
- **Field requirement:** defmod has `compare: fn(F, F) -> Compare.Ordering`
- **Already in stdlib:** `Compare.T[A] = { compare: fn(A, A) -> Ordering }`

#### Serialize
- **Produces:** `serialize: fn(A, Ser) -> Void`
- **Approach:** Visitor/event pattern (like Rust serde) — streams directly to format writer, no intermediate allocation
- **Struct:** calls `ser.struct(name, len, body)` where body adds fields via `StructSer`
- **Sum type:** calls `ser.variant(...)` or `ser.newtype(...)` depending on variant arity
- **Field requirement:** defmod has `serialize: fn(F, Ser) -> Void`
- **New stdlib module needed:** `Serialize` with `Ser`, `StructSer`, `VariantSer` types

```sasq
Serialize {
  type StructSer = {
    field: fn[F](String, F, T[F]) -> Void,
  },

  type VariantSer = {
    field: fn[F](String, F, T[F]) -> Void,
  },

  type Ser = {
    bool: fn(Boolean) -> Void,
    int: fn(Int) -> Void,
    float: fn(Float) -> Void,
    string: fn(String) -> Void,
    struct: fn[R](String, Int, fn(StructSer) -> R) -> R,
    variant: fn[R](String, String, Int, Int, fn(VariantSer) -> R) -> R,
    newtype: fn[A](String, String, Int, A, T[A]) -> Void,
  },

  type T[A] = { serialize: fn(A, Ser) -> Void, .. },
}
```

Lambda-scoped lifecycle — `struct` and `variant` take a callback instead of returning a state object with `end()`. The format controls begin/end automatically:

```java
// Bootstrap-generated for Person { type T = { name: String, age: Int } }:
void serialize(Object struct, Ser ser) {
    ser.struct("Person", 2, (StructSer ss) -> {
        ss.field("name", struct.name, String.INSTANCE);  // String's T[String]
        ss.field("age",  struct.age,  Int.INSTANCE);     // Int's T[Int]
    });
}
```

Primitives:
```sasq
String { serialize = fn(s: String, ser: Serialize.Ser): Void -> ser.string(s) }
Int    { serialize = fn(n: Int, ser: Serialize.Ser): Void -> ser.int(n) }
```

Jackson adapter wraps `JsonGenerator`:
```sasq
JacksonSer {
  use foreign com/fasterxml/jackson/core/JsonGenerator,

  fromGenerator = fn(gen: JsonGenerator): Serialize.Ser -> struct {
    string = fn(s: String): Void -> gen#writeString(s),
    int = fn(n: Int): Void -> gen#writeNumber(n),
    // ...
    struct = fn[R](name: String, len: Int, body: fn(Serialize.StructSer) -> R): R -> {
      gen#writeStartObject()
      let result = body(struct {
        field = fn[F](key: String, value: F, ser: Serialize.T[F]): Void -> {
          gen#writeFieldName(key)
          ser.serialize(value, fromGenerator(gen))
        },
      })
      gen#writeEndObject()
      result
    },
    variant = fn[R](typeName: String, variantName: String, idx: Int, len: Int,
                     body: fn(Serialize.VariantSer) -> R): R -> {
      gen#writeStartObject()
      gen#writeFieldName(variantName)
      gen#writeStartObject()
      let result = body(struct {
        field = fn[F](key: String, value: F, ser: Serialize.T[F]): Void -> {
          gen#writeFieldName(key)
          ser.serialize(value, fromGenerator(gen))
        },
      })
      gen#writeEndObject()
      gen#writeEndObject()
      result
    },
    newtype = fn[A](typeName: String, variantName: String, idx: Int,
                     value: A, ser: Serialize.T[A]): Void -> {
      gen#writeStartObject()
      gen#writeFieldName(variantName)
      ser.serialize(value, fromGenerator(gen))
      gen#writeEndObject()
    },
  },
}
```

#### Deserialize
- **Produces:** `deserialize: fn(MapAccess) -> Result.T[A, String]`
- **Approach:** Same visitor pattern — reads directly from format reader
- **Struct:** iterate fields via `MapAccess`, dispatch to per-field deserializer
- **Sum type:** read variant tag, dispatch to variant deserializer
- **Field requirement:** defmod has `deserialize: fn(De) -> Result.T[F, String]`
- **New stdlib module needed:** `Deserialize` with `De`, `MapAccess` types

```sasq
Deserialize {
  type De = {
    string: fn() -> Result.T[String, String],
    int: fn() -> Result.T[Int, String],
    float: fn() -> Result.T[Float, String],
    bool: fn() -> Result.T[Boolean, String],
    struct: fn[A](String, List[String], fn(MapAccess) -> Result.T[A, String])
              -> Result.T[A, String],
    variant: fn[A](String, List[String], fn(String, MapAccess) -> Result.T[A, String])
               -> Result.T[A, String],
  },

  type MapAccess = {
    nextField: fn() -> Option.T[String],
    value: fn[F](T[F]) -> Result.T[F, String],
  },

  type T[A] = { deserialize: fn(De) -> Result.T[A, String], .. },
}
```

Bootstrap-generated deserialize for Person:
```java
Result<PersonT, String> deserialize(De de) {
    return de.struct("Person", ["name", "age"], (MapAccess access) -> {
        String name = null;
        Integer age = null;
        while (access.nextField() is Some(fieldName)) {
            switch (fieldName) {
                case "name" -> name = access.value(String.INSTANCE).unwrap();
                case "age"  -> age = access.value(Int.INSTANCE).unwrap();
            }
        }
        if (name == null) return Result.Err("missing field 'name'");
        if (age == null) return Result.Err("missing field 'age'");
        return Result.Ok(new PersonT(name, age));
    });
}
```

Jackson adapter wraps `JsonParser`:
```sasq
JacksonDe {
  use foreign com/fasterxml/jackson/core/JsonParser,

  fromParser = fn(parser: JsonParser): Deserialize.De -> struct {
    string = fn(): Result.T[String, String] -> Result.Ok(parser#getText()),
    int = fn(): Result.T[Int, String] -> Result.Ok(parser#getIntValue()),
    struct = fn[A](name: String, fields: List[String],
                    body: fn(Deserialize.MapAccess) -> Result.T[A, String])
               -> Result.T[A, String] -> {
      parser#nextToken()  // START_OBJECT
      let access = struct {
        nextField = fn(): Option.T[String] -> {
          let tok = parser#nextToken()
          if tok#toString() == "FIELD_NAME"
            then Option.Some(parser#getCurrentName())
            else Option.None
        },
        value = fn[F](deser: Deserialize.T[F]): Result.T[F, String] -> {
          parser#nextToken()
          deser.deserialize(fromParser(parser))
        },
      }
      body(access)
    },
  },
}
```

**Note:** Both `Serialize` and `Deserialize` use rank-2 polymorphic struct fields (e.g., `field: fn[F](String, F, T[F]) -> Void`). Function type nodes don't support type parameters yet — this needs to be added to the parser (`functionType` rule). See disabled test `structField_polymorphicFunction`.

**Tests:**
- `..Eq.derive[T]()` on struct type → `equals` works
- `..ToString.derive[T]()` on struct type → `toString` works
- `..Hash.derive[T]()` on struct type → `hashCode` works
- `..Compare.derive[T]()` on struct type → `compare` works
- `..Serialize.derive[T]()` on struct type → serializes to `Value`
- `..Deserialize.derive[T]()` on struct type → round-trips with Serialize
- Derive on sum type → match-based dispatch for each trait
- Multiple derives spread → all functions present
- Error: field type missing trait → clear error message

### Phase 2: General comptime evaluation

- Compiler evaluates comptime function bodies during compilation
- `Comptime.fields()` requires comptime loop unrolling (like Zig's `inline for`) since field types are heterogeneous
- With modular implicits, per-field trait dispatch simplifies to `Eq.equals(fieldA, fieldB)` — implicit resolution finds the right impl, no `lookupModule` needed
- `Comptime.error(msg)` for custom validation
- Users write fully custom derives (e.g., domain-specific serialization)
- This phase needs real design work on how comptime evaluation interacts with name resolution and type checking

## Resolved questions

1. **`type T` convention**: Not needed. The type is passed explicitly as a type parameter: `..Eq.derive[T]()` vs `..Eq.derive[Config]()`.

2. **Derive dependencies**: Derives can declare requirements. E.g., `Ord.derive` requires `equals` to exist. The compiler validates after all spreads are merged — if a dependency is missing, error: "Ord.derive requires 'equals: fn(T, T) -> Boolean'. Add ..Eq.derive[T]() or define equals manually." The exact mechanism (parameter type, metadata, etc.) is TBD, but the shape is: derives declare requirements, compiler checks the final module.

3. **Derive for generic types**: `type T[A] = { value: A }` — the derived `equals` takes an explicit trait instance parameter: `equals = fn[A](eqA: Eq.T[A], a: T[A], b: T[A]): Boolean`. When modular implicits arrive, `eqA` becomes implicit. No hole dug.

4. **Duplicate field conflicts**: Compile error. If `..Eq.derive[T]()` produces `equals` and the module already has a hand-written `equals`, it's a duplicate struct field error. Same behavior as existing struct spread conflicts.

5. **`comptime` keyword**: Phase 1 adds `comptime` to the parser for the `derive` member type but doesn't evaluate it. The keyword marks "this function's return type is used at compile time." Full comptime evaluation is phase 2.

## Example: Full derived module

```sasq
// Input
Person {
  type T = { name: String, age: Int },
  ..Eq.derive[T](),
  ..ToString.derive[T](),
}

// What the compiler sees (conceptually):
Person {
  type T = { name: String, age: Int },
  equals = fn(a: T, b: T): Boolean -> /* invokedynamic: deriveEquals */,
  toString = fn(val: T): String -> /* invokedynamic: deriveToString */,
}

// Usage
let p1 = Person.T { name = "Alice", age = 30 }
let p2 = Person.T { name = "Alice", age = 30 }
Person.equals(p1, p2)    // true
Person.toString(p1)       // "{ name: Alice, age: 30 }"
```
