# Plan: Module Derives

## Overview

Add a `derive` mechanism that automatically generates trait functions (Eq, ToString, Hash, Serialize, Deserialize, etc.) for modules based on their type definitions. Derives are **compiler-recognized** spread patterns that emit `invokedynamic` calls backed by bootstrap methods.

**Key insight:** The compiler only needs to know what functions are added and their types. The actual implementation uses `invokedynamic` — the compiler passes full type info (field names, field types, defmod class names) as bootstrap args, so the bootstrap method constructs method handles directly with no runtime reflection. You only pay for what you use.

## Syntax

Derives use struct spread — no new keyword needed:

```sasq
Person {
  type T = { name: String, age: Int },
  ..Eq.derive[T](),
  ..ToString.derive[T](),
}
```

`Eq.derive[T]()` is a call that returns a struct with the derived functions. `..` spreads those functions into the module. The compiler recognizes the `..Module.derive[T]()` pattern, reads the declared return type to know what's added, and emits `invokedynamic` at runtime.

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
- **No new syntax** — uses existing struct spread
- **Composable** — the same mechanism works for user-defined derives in the future
- **Uses existing type checking** — the compiler already knows how to type-check struct spreads

### Error messages

The compiler detects the `..Module.derive[T]()` pattern and produces derive-specific errors:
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

## Defining module (defmod)

The **defining module** (defmod) for a type is the module where the type is defined:
- `String` type → `String` module
- `Int` type → `Int` module
- `Person.T` type → `Person` module

Used for derive field validation: when processing `..Eq.derive[{ name: String, age: Int }]()`, the compiler checks each field type's defmod has the required function (`String` module has `equals`, `Int` module has `equals`).

## Compile-time behavior

When the compiler sees `..Eq.derive[T]()` on a module with `type T = { name: String, age: Int }`:

1. **Recognize the pattern** `..Module.derive[T]()` as a derive spread
2. **Look up the trait module** (`Eq`) and its `derive` member
3. **Read the declared return type**: `{ equals: fn(A, A) -> Boolean }`
4. **Instantiate** `A` with `T`: return type becomes `{ equals: fn(T, T) -> Boolean }`
5. **Validate field types**: For each field in `T`, look up the field type's defmod and check it has the required function — not just name, but full type signature
6. **Merge** the return type's fields into the module via struct spread (existing logic)
7. **Emit**: Derived function backed by `invokedynamic`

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

## Built-in derives

### Eq
- **Produces:** `equals: fn(A, A) -> Boolean`
- **Struct:** pairwise field equality via defmod's `equals`, AND results
- **Sum type:** same variant check + delegate to variant field equality
- **Field requirement:** defmod has `equals: fn(F, F) -> Boolean`
- **Already in stdlib:** `Eq.T[A] = { equals: fn(A, A) -> Boolean, .. }`

### ToString
- **Produces:** `toString: fn(A) -> String`
- **Struct:** `"{ name: Alice, age: 30 }"` — field names + defmod's `toString` per field
- **Sum type:** `"Circle(5)"` or `"Rect(3, 4)"` — variant name + field toString
- **Field requirement:** defmod has `toString: fn(F) -> String`
- **Already in stdlib:** `ToString.T[A] = { toString: fn(A) -> String, .. }`

### Hash
- **Produces:** `hashCode: fn(A) -> Int`
- **Struct:** combine field hashes: `result = result * 31 + defmod.hashCode(field)`
- **Sum type:** variant ordinal mixed with variant field hashes
- **Field requirement:** defmod has `hashCode: fn(F) -> Int`
- **Already in stdlib:** `Hash.T[A] = { hashCode: fn(A) -> Int, .. }`

### Compare
- **Produces:** `compare: fn(A, A) -> Compare.Ordering`
- **Struct:** lexicographic field comparison — compare first field, if Equal compare next, etc.
- **Sum type:** different variants → compare by ordinal. Same variant → compare fields
- **Field requirement:** defmod has `compare: fn(F, F) -> Compare.Ordering`
- **Already in stdlib:** `Compare.T[A] = { compare: fn(A, A) -> Ordering }`

### Serialize
- **Produces:** `serialize: fn[E](A, Serializer.T[E]) -> Result.T[(), E]`
- **Approach:** Visitor/event pattern (like Rust serde) — streams directly to format writer, no intermediate allocation
- **Struct:** calls `serializer.struct(name, len, body)` where body adds fields via `Serializer.Struct`
- **Sum type:** calls `serializer.newtypeVariant(...)` or `serializer.tupleVariant(...)` depending on variant arity
- **Field requirement:** defmod has `serialize: fn[E](F, Serializer.T[E]) -> Result.T[(), E]`
- **New stdlib modules:** `Serialize` (trait) and `Serializer` (format driver)

### Deserialize
- **Produces:** `deserialize: fn[E](Deserializer.T[E]) -> Result.T[A, E]`
- **Approach:** Same visitor pattern — reads directly from format reader
- **Struct:** calls `deserializer.struct(name, fields, body)` where body iterates `FieldAccess`
- **Sum type:** calls `deserializer.variant(name, variants, body)` where body receives variant name + `FieldAccess`
- **Field requirement:** defmod has `deserialize: fn[E](Deserializer.T[E]) -> Result.T[F, E]`
- **New stdlib modules:** `Deserialize` (trait) and `Deserializer` (format driver)

## Serialize / Deserialize type definitions

### Serialize module

```sasq
// The trait — modules satisfy this by having a `serialize` function
// E is the error type, determined by the Serializer implementation
Serialize {
  type T[A] = { serialize: fn[E](value: A, serializer: Serializer.T[E]) -> Result.T[(), E], .. },
}
```

### Serializer module

```sasq
// The format driver — parameterized by error type E
Serializer {
  // Passed to the body lambda of T.struct/structVariant — add named fields
  type Struct[E] = {
    field: fn[F](name: String, value: F, ser: Serialize.T[F]) -> Result.T[(), E],
  },

  // Passed to the body lambda of T.tuple/tupleVariant — add positional elements
  type Tuple[E] = {
    element: fn[F](value: F, ser: Serialize.T[F]) -> Result.T[(), E],
  },

  // Passed to the body lambda of T.seq — add sequential elements
  type Seq[E] = {
    element: fn[F](value: F, ser: Serialize.T[F]) -> Result.T[(), E],
  },

  // Passed to the body lambda of T.map — add key-value pairs
  type Map[E] = {
    entry: fn[K, V](key: K, value: V, keySer: Serialize.T[K], valueSer: Serialize.T[V])
             -> Result.T[(), E],
  },

  type T[E] = {
    // Primitives
    bool: fn(Boolean) -> Result.T[(), E],
    int: fn(Int) -> Result.T[(), E],
    long: fn(Long) -> Result.T[(), E],
    float: fn(Float) -> Result.T[(), E],
    double: fn(Double) -> Result.T[(), E],
    string: fn(String) -> Result.T[(), E],

    // Option — distinct from variant so formats can use native null/absent
    some: fn[F](value: F, ser: Serialize.T[F]) -> Result.T[(), E],
    none: fn() -> Result.T[(), E],

    // Structs — named fields (lambda-scoped lifecycle)
    struct: fn(name: String, numFields: Int,
               body: fn(Struct[E]) -> Result.T[(), E]) -> Result.T[(), E],

    // Tuples — positional fields (lambda-scoped lifecycle)
    tuple: fn(numFields: Int,
              body: fn(Tuple[E]) -> Result.T[(), E]) -> Result.T[(), E],

    // Newtype — single-value wrapper (not a variant, e.g. `type UserId = Int`)
    newtype: fn[F](name: String, value: F, ser: Serialize.T[F]) -> Result.T[(), E],

    // Sum type variants
    unitVariant: fn(typeName: String, variantName: String, variantIndex: Int)
                   -> Result.T[(), E],
    newtypeVariant: fn[F](typeName: String, variantName: String, variantIndex: Int,
                           value: F, ser: Serialize.T[F]) -> Result.T[(), E],
    tupleVariant: fn(typeName: String, variantName: String, variantIndex: Int,
                      numFields: Int, body: fn(Tuple[E]) -> Result.T[(), E])
                    -> Result.T[(), E],
    structVariant: fn(typeName: String, variantName: String, variantIndex: Int,
                       numFields: Int, body: fn(Struct[E]) -> Result.T[(), E])
                     -> Result.T[(), E],

    // Collections (lambda-scoped lifecycle)
    seq: fn(numElements: Int, body: fn(Seq[E]) -> Result.T[(), E]) -> Result.T[(), E],
    map: fn(numEntries: Int, body: fn(Map[E]) -> Result.T[(), E]) -> Result.T[(), E],
  },
}
```

Lambda-scoped lifecycle — `struct`, `tuple`, `seq`, `map`, and variant methods take a callback instead of returning a state object with `end()`. The format controls begin/end automatically. No dangling `end()` calls, no resource leaks if something throws.

### Deserialize module

```sasq
// The trait — modules satisfy this by having a `deserialize` function
// E is the error type, determined by the Deserializer implementation
Deserialize {
  type T[A] = { deserialize: fn[E](deserializer: Deserializer.T[E]) -> Result.T[A, E], .. },
}
```

### Deserializer module

```sasq
// The format driver — parameterized by error type E
Deserializer {
  // Iterates over struct fields — format controls iteration order
  type FieldAccess[E] = {
    nextField: fn() -> Result.T[Option.T[String], E],
    value: fn[F](deser: Deserialize.T[F]) -> Result.T[F, E],
  },

  // Iterates over sequential elements (tuples, seqs)
  type SeqAccess[E] = {
    nextElement: fn[F](deser: Deserialize.T[F]) -> Result.T[Option.T[F], E],
  },

  // Iterates over map entries
  type MapAccess[E] = {
    nextEntry: fn[K, V](keyDeser: Deserialize.T[K], valueDeser: Deserialize.T[V])
                 -> Result.T[Option.T[(K, V)], E],
  },

  type T[E] = {
    // Primitives
    bool: fn() -> Result.T[Boolean, E],
    int: fn() -> Result.T[Int, E],
    long: fn() -> Result.T[Long, E],
    float: fn() -> Result.T[Float, E],
    double: fn() -> Result.T[Double, E],
    string: fn() -> Result.T[String, E],

    // Option — distinct from variant so formats can use native null/absent
    option: fn[F](deser: Deserialize.T[F]) -> Result.T[Option.T[F], E],

    // Structs — named fields (lambda-scoped lifecycle)
    struct: fn[A](name: String, fieldNames: List[String],
                   body: fn(FieldAccess[E]) -> Result.T[A, E]) -> Result.T[A, E],

    // Tuples — positional fields (lambda-scoped lifecycle)
    tuple: fn[A](numFields: Int,
                  body: fn(SeqAccess[E]) -> Result.T[A, E]) -> Result.T[A, E],

    // Newtype — single-value wrapper
    newtype: fn[F](name: String, deser: Deserialize.T[F]) -> Result.T[F, E],

    // Sum type variants
    variant: fn[A](typeName: String, variantNames: List[String],
                    body: fn(variantName: String, FieldAccess[E]) -> Result.T[A, E])
              -> Result.T[A, E],

    // Collections (lambda-scoped lifecycle)
    seq: fn[A](body: fn(SeqAccess[E]) -> Result.T[A, E]) -> Result.T[A, E],
    map: fn[A](body: fn(MapAccess[E]) -> Result.T[A, E]) -> Result.T[A, E],
  },
}
```

**Note on rank-2 types:** Both `Serialize` and `Deserialize` use rank-2 polymorphic struct fields (e.g., `field: fn[F](String, F, Serialize.T[F]) -> Result.T[(), E]`). Function type nodes with type parameters (`fn[A](...) -> ...` in type position) are now supported — parser and type resolution handle them correctly.

## Bootstrap-generated code examples

### Serialize

Bootstrap-generated serialize for `Person { type T = { name: String, age: Int } }`:
```java
Result serialize(Object struct, Serializer serializer) {
    return serializer.struct("Person", 2, ss -> {
        var r1 = ss.field("name", struct.name, String.INSTANCE);
        if (r1.isErr()) return r1;
        return ss.field("age", struct.age, Int.INSTANCE);
    });
}
```

Bootstrap-generated serialize for `Shape { type T = | Circle(Float) | Rect(Float, Float) | None }`:
```java
Result serialize(Object shape, Serializer serializer) {
    if (shape instanceof Circle c) {
        return serializer.newtypeVariant("Shape", "Circle", 0, c.value(), Float.INSTANCE);
    } else if (shape instanceof Rect r) {
        return serializer.tupleVariant("Shape", "Rect", 1, 2, ts -> {
            var r1 = ts.element(r.width(), Float.INSTANCE);
            if (r1.isErr()) return r1;
            return ts.element(r.height(), Float.INSTANCE);
        });
    } else {
        return serializer.unitVariant("Shape", "None", 2);
    }
}
```

Bootstrap-generated serialize for a tuple `(Int, String)`:
```java
Result serialize(Object tuple, Serializer serializer) {
    return serializer.tuple(2, ts -> {
        var r1 = ts.element(tuple._0, Int.INSTANCE);
        if (r1.isErr()) return r1;
        return ts.element(tuple._1, String.INSTANCE);
    });
}
```

Non-variant newtype `type UserId = Int`:
```java
Result serialize(Object value, Serializer serializer) {
    return serializer.newtype("UserId", value, Int.INSTANCE);
}
```

### Deserialize

Bootstrap-generated deserialize for `Person { type T = { name: String, age: Int } }`:
```java
Result<PersonT, E> deserialize(Deserializer deserializer) {
    return deserializer.struct("Person", List.of("name", "age"), (FieldAccess fields) -> {
        String name = null;
        Integer age = null;
        while (fields.nextField() is Ok(Some(fieldName))) {
            switch (fieldName) {
                case "name" -> { var r = fields.value(String.INSTANCE); if (r.isErr()) return r.cast(); name = r.unwrap(); }
                case "age"  -> { var r = fields.value(Int.INSTANCE);    if (r.isErr()) return r.cast(); age = r.unwrap(); }
                default -> {} // skip unknown fields
            }
        }
        if (name == null) return Result.Err("missing field 'name'");
        if (age == null) return Result.Err("missing field 'age'");
        return Result.Ok(new PersonT(name, age));
    });
}
```

Bootstrap-generated deserialize for `Shape { type T = | Circle(Float) | Rect(Float, Float) | None }`:
```java
Result<ShapeT, E> deserialize(Deserializer deserializer) {
    return deserializer.variant("Shape", List.of("Circle", "Rect", "None"),
        (String variantName, FieldAccess fields) -> {
            return switch (variantName) {
                case "Circle" -> {
                    var r = fields.value(Float.INSTANCE);
                    if (r.isErr()) yield r.cast();
                    yield Result.Ok(new Circle(r.unwrap()));
                }
                case "Rect" -> {
                    Float _0 = null, _1 = null;
                    while (fields.nextField() is Ok(Some(f))) {
                        switch (f) {
                            case "_0" -> { var r = fields.value(Float.INSTANCE); if (r.isErr()) yield r.cast(); _0 = r.unwrap(); }
                            case "_1" -> { var r = fields.value(Float.INSTANCE); if (r.isErr()) yield r.cast(); _1 = r.unwrap(); }
                        }
                    }
                    if (_0 == null || _1 == null) yield Result.Err("missing variant fields");
                    yield Result.Ok(new Rect(_0, _1));
                }
                case "None" -> Result.Ok(Shape.None);
                default -> Result.Err("unknown variant: " + variantName);
            };
        });
}
```

Bootstrap-generated deserialize for a tuple `(Int, String)`:
```java
Result<Tuple2, E> deserialize(Deserializer deserializer) {
    return deserializer.tuple(2, (SeqAccess seq) -> {
        var r0 = seq.nextElement(Int.INSTANCE);
        if (r0.isErr()) return r0.cast();
        var r1 = seq.nextElement(String.INSTANCE);
        if (r1.isErr()) return r1.cast();
        return Result.Ok(new Tuple2(r0.unwrap().unwrap(), r1.unwrap().unwrap()));
    });
}
```

## Stdlib implementations

### Serialize — primitives

```sasq
String  { serialize = fn[E](s: String, ser: Serializer.T[E]): Result.T[(), E] -> ser.string(s) }
Int     { serialize = fn[E](n: Int, ser: Serializer.T[E]): Result.T[(), E] -> ser.int(n) }
Long    { serialize = fn[E](n: Long, ser: Serializer.T[E]): Result.T[(), E] -> ser.long(n) }
Float   { serialize = fn[E](f: Float, ser: Serializer.T[E]): Result.T[(), E] -> ser.float(f) }
Double  { serialize = fn[E](d: Double, ser: Serializer.T[E]): Result.T[(), E] -> ser.double(d) }
Boolean { serialize = fn[E](b: Boolean, ser: Serializer.T[E]): Result.T[(), E] -> ser.bool(b) }
```

### Serialize — Option, List, Map

```sasq
Option {
  serialize = fn[A, E](opt: Option.T[A], ser: Serializer.T[E],
                         elemSer: Serialize.T[A]): Result.T[(), E] ->
    match opt {
      Some(value) -> ser.some(value, elemSer),
      None -> ser.none(),
    },
}

List {
  serialize = fn[A, E](list: List.T[A], ser: Serializer.T[E],
                         elemSer: Serialize.T[A]): Result.T[(), E] ->
    ser.seq(List.length(list), fn(ss: Serializer.Seq[E]): Result.T[(), E] ->
      list |> List.foldResult(Result.Ok(()), fn(_, elem: A): Result.T[(), E] ->
        ss.element(elem, elemSer)
      )
    ),
}

Map {
  serialize = fn[K, V, E](m: Map.T[K, V], ser: Serializer.T[E],
                             keySer: Serialize.T[K], valueSer: Serialize.T[V])
                : Result.T[(), E] ->
    ser.map(Map.size(m), fn(ms: Serializer.Map[E]): Result.T[(), E] ->
      m |> Map.foldResult(Result.Ok(()), fn(_, key: K, value: V): Result.T[(), E] ->
        ms.entry(key, value, keySer, valueSer)
      )
    ),
}
```

### Deserialize — primitives

```sasq
String  { deserialize = fn[E](d: Deserializer.T[E]): Result.T[String, E] -> d.string() }
Int     { deserialize = fn[E](d: Deserializer.T[E]): Result.T[Int, E] -> d.int() }
Long    { deserialize = fn[E](d: Deserializer.T[E]): Result.T[Long, E] -> d.long() }
Float   { deserialize = fn[E](d: Deserializer.T[E]): Result.T[Float, E] -> d.float() }
Double  { deserialize = fn[E](d: Deserializer.T[E]): Result.T[Double, E] -> d.double() }
Boolean { deserialize = fn[E](d: Deserializer.T[E]): Result.T[Boolean, E] -> d.bool() }
```

### Deserialize — Option, List, Map

```sasq
Option {
  deserialize = fn[A, E](d: Deserializer.T[E],
                           elemDeser: Deserialize.T[A]): Result.T[Option.T[A], E] ->
    d.option(elemDeser),
}

List {
  deserialize = fn[A, E](d: Deserializer.T[E],
                           elemDeser: Deserialize.T[A]): Result.T[List.T[A], E] ->
    d.seq(fn(seq: Deserializer.SeqAccess[E]): Result.T[List.T[A], E] ->
      loop (let acc = List.empty()) ->
        match seq.nextElement(elemDeser) {
          Result.Ok(Option.Some(elem)) -> recur(List.append(acc, elem)),
          Result.Ok(Option.None) -> Result.Ok(acc),
          Result.Err(e) -> Result.Err(e),
        }
    ),
}

Map {
  deserialize = fn[K, V, E](d: Deserializer.T[E],
                               keyDeser: Deserialize.T[K], valueDeser: Deserialize.T[V])
                  : Result.T[Map.T[K, V], E] ->
    d.map(fn(ma: Deserializer.MapAccess[E]): Result.T[Map.T[K, V], E] ->
      loop (let acc = Map.empty()) ->
        match ma.nextEntry(keyDeser, valueDeser) {
          Result.Ok(Option.Some((key, value))) -> recur(Map.put(acc, key, value)),
          Result.Ok(Option.None) -> Result.Ok(acc),
          Result.Err(e) -> Result.Err(e),
        }
    ),
}
```

## Jackson adapter examples

### JacksonSerializer

```sasq
JacksonSerializer {
  use foreign com/fasterxml/jackson/core/JsonGenerator,

  type Error = String,

  structBody = fn(gen: JsonGenerator): Serializer.Struct[Error] -> struct {
    field = fn[F](key: String, value: F, ser: Serialize.T[F]): Result.T[(), Error] -> {
      gen#writeFieldName(key)
      ser.serialize(value, fromGenerator(gen))
    },
  },

  tupleBody = fn(gen: JsonGenerator): Serializer.Tuple[Error] -> struct {
    element = fn[F](value: F, ser: Serialize.T[F]): Result.T[(), Error] ->
      ser.serialize(value, fromGenerator(gen)),
  },

  fromGenerator = fn(gen: JsonGenerator): Serializer.T[Error] -> struct {
    bool = fn(b: Boolean): Result.T[(), Error] -> Result.Ok(gen#writeBoolean(b)),
    int = fn(n: Int): Result.T[(), Error] -> Result.Ok(gen#writeNumber(n)),
    long = fn(n: Long): Result.T[(), Error] -> Result.Ok(gen#writeNumber(n)),
    float = fn(f: Float): Result.T[(), Error] -> Result.Ok(gen#writeNumber(f)),
    double = fn(d: Double): Result.T[(), Error] -> Result.Ok(gen#writeNumber(d)),
    string = fn(s: String): Result.T[(), Error] -> Result.Ok(gen#writeString(s)),
    some = fn[F](value: F, ser: Serialize.T[F]): Result.T[(), Error] ->
      ser.serialize(value, fromGenerator(gen)),
    none = fn(): Result.T[(), Error] -> Result.Ok(gen#writeNull()),
    struct = fn(name: String, numFields: Int,
                 body: fn(Serializer.Struct[Error]) -> Result.T[(), Error])
               : Result.T[(), Error] -> {
      gen#writeStartObject()
      let result = body(structBody(gen))
      gen#writeEndObject()
      result
    },
    tuple = fn(numFields: Int,
                body: fn(Serializer.Tuple[Error]) -> Result.T[(), Error])
              : Result.T[(), Error] -> {
      gen#writeStartArray()
      let result = body(tupleBody(gen))
      gen#writeEndArray()
      result
    },
    newtype = fn[F](name: String, value: F, ser: Serialize.T[F]): Result.T[(), Error] ->
      ser.serialize(value, fromGenerator(gen)),
    unitVariant = fn(typeName: String, variantName: String, variantIndex: Int)
                    : Result.T[(), Error] ->
      Result.Ok(gen#writeString(variantName)),
    newtypeVariant = fn[F](typeName: String, variantName: String, variantIndex: Int,
                            value: F, ser: Serialize.T[F]): Result.T[(), Error] -> {
      gen#writeStartObject()
      gen#writeFieldName(variantName)
      let result = ser.serialize(value, fromGenerator(gen))
      gen#writeEndObject()
      result
    },
    tupleVariant = fn(typeName: String, variantName: String, variantIndex: Int,
                       numFields: Int, body: fn(Serializer.Tuple[Error]) -> Result.T[(), Error])
                     : Result.T[(), Error] -> {
      gen#writeStartObject()
      gen#writeFieldName(variantName)
      gen#writeStartArray()
      let result = body(tupleBody(gen))
      gen#writeEndArray()
      gen#writeEndObject()
      result
    },
    structVariant = fn(typeName: String, variantName: String, variantIndex: Int,
                        numFields: Int, body: fn(Serializer.Struct[Error]) -> Result.T[(), Error])
                      : Result.T[(), Error] -> {
      gen#writeStartObject()
      gen#writeFieldName(variantName)
      gen#writeStartObject()
      let result = body(structBody(gen))
      gen#writeEndObject()
      gen#writeEndObject()
      result
    },
    seq = fn(numElements: Int, body: fn(Serializer.Seq[Error]) -> Result.T[(), Error])
            : Result.T[(), Error] -> {
      gen#writeStartArray()
      let result = body(struct {
        element = fn[F](value: F, ser: Serialize.T[F]): Result.T[(), Error] ->
          ser.serialize(value, fromGenerator(gen)),
      })
      gen#writeEndArray()
      result
    },
    map = fn(numEntries: Int, body: fn(Serializer.Map[Error]) -> Result.T[(), Error])
            : Result.T[(), Error] -> {
      gen#writeStartObject()
      let result = body(struct {
        entry = fn[K, V](key: K, value: V, keySer: Serialize.T[K],
                          valueSer: Serialize.T[V]): Result.T[(), Error] -> {
          // TODO: key serialization to string
          valueSer.serialize(value, fromGenerator(gen))
        },
      })
      gen#writeEndObject()
      result
    },
  },
}
```

### JacksonDeserializer

```sasq
JacksonDeserializer {
  use foreign com/fasterxml/jackson/core/JsonParser,
  use foreign com/fasterxml/jackson/core/JsonToken,

  type Error = String,

  fieldAccess = fn(parser: JsonParser): Deserializer.FieldAccess[Error] -> struct {
    nextField = fn(): Result.T[Option.T[String], Error] ->
      if parser#nextToken() == JsonToken#FIELD_NAME
        then Result.Ok(Option.Some(parser#currentName()))
        else Result.Ok(Option.None),
    value = fn[F](deser: Deserialize.T[F]): Result.T[F, Error] -> {
      parser#nextToken()
      deser.deserialize(fromParser(parser))
    },
  },

  seqAccess = fn(parser: JsonParser): Deserializer.SeqAccess[Error] -> struct {
    nextElement = fn[F](deser: Deserialize.T[F]): Result.T[Option.T[F], Error] ->
      if parser#nextToken() == JsonToken#END_ARRAY
        then Result.Ok(Option.None)
        else deser.deserialize(fromParser(parser)) |> Result.map(fn(v) -> Option.Some(v)),
  },

  mapAccess = fn(parser: JsonParser): Deserializer.MapAccess[Error] -> struct {
    nextEntry = fn[K, V](keyDeser: Deserialize.T[K], valueDeser: Deserialize.T[V])
                  : Result.T[Option.T[(K, V)], Error] ->
      if parser#nextToken() == JsonToken#END_OBJECT
        then Result.Ok(Option.None)
        else {
          let key = keyDeser.deserialize(fromParser(parser))
          parser#nextToken()
          let value = valueDeser.deserialize(fromParser(parser))
          Result.Ok(Option.Some((key, value)))  // TODO: handle errors
        },
  },

  fromParser = fn(parser: JsonParser): Deserializer.T[Error] -> struct {
    bool = fn(): Result.T[Boolean, Error] -> Result.Ok(parser#getBooleanValue()),
    int = fn(): Result.T[Int, Error] -> Result.Ok(parser#getIntValue()),
    long = fn(): Result.T[Long, Error] -> Result.Ok(parser#getLongValue()),
    float = fn(): Result.T[Float, Error] -> Result.Ok(parser#getFloatValue()),
    double = fn(): Result.T[Double, Error] -> Result.Ok(parser#getDoubleValue()),
    string = fn(): Result.T[String, Error] -> Result.Ok(parser#getText()),
    option = fn[F](deser: Deserialize.T[F]): Result.T[Option.T[F], Error] ->
      if parser#currentToken() == JsonToken#VALUE_NULL
        then Result.Ok(Option.None)
        else deser.deserialize(fromParser(parser)) |> Result.map(fn(v) -> Option.Some(v)),
    struct = fn[A](name: String, fieldNames: List[String],
                    body: fn(Deserializer.FieldAccess[Error]) -> Result.T[A, Error])
               : Result.T[A, Error] -> {
      parser#nextToken()  // START_OBJECT
      body(fieldAccess(parser))
    },
    tuple = fn[A](numFields: Int,
                    body: fn(Deserializer.SeqAccess[Error]) -> Result.T[A, Error])
               : Result.T[A, Error] -> {
      parser#nextToken()  // START_ARRAY
      body(seqAccess(parser))
    },
    newtype = fn[F](name: String, deser: Deserialize.T[F]): Result.T[F, Error] ->
      deser.deserialize(fromParser(parser)),
    variant = fn[A](typeName: String, variantNames: List[String],
                     body: fn(String, Deserializer.FieldAccess[Error]) -> Result.T[A, Error])
                : Result.T[A, Error] -> {
      if parser#currentToken() == JsonToken#VALUE_STRING then {
        let variantName = parser#getText()
        body(variantName, fieldAccess(parser))
      } else {
        parser#nextToken()  // START_OBJECT
        parser#nextToken()  // FIELD_NAME (variant name)
        let variantName = parser#currentName()
        parser#nextToken()  // value or START_OBJECT
        let result = body(variantName, fieldAccess(parser))
        parser#nextToken()  // END_OBJECT (outer)
        result
      }
    },
    seq = fn[A](body: fn(Deserializer.SeqAccess[Error]) -> Result.T[A, Error])
            : Result.T[A, Error] -> {
      parser#nextToken()  // START_ARRAY
      body(seqAccess(parser))
    },
    map = fn[A](body: fn(Deserializer.MapAccess[Error]) -> Result.T[A, Error])
            : Result.T[A, Error] -> {
      parser#nextToken()  // START_OBJECT
      body(mapAccess(parser))
    },
  },
}
```

### Usage examples

```sasq
// Serialize
let person = Person.T { name = "Alice", age = 30 }
Person.serialize(person, JacksonSerializer.fromGenerator(gen))
// Output: {"name":"Alice","age":30}

let shape = Shape.Circle(3.14)
Shape.serialize(shape, JacksonSerializer.fromGenerator(gen))
// Output: {"Circle":3.14}

let none: Shape.T = Shape.None
Shape.serialize(none, JacksonSerializer.fromGenerator(gen))
// Output: "None"

// Deserialize
let person = Person.deserialize(JacksonDeserializer.fromParser(parser))
// Reads: {"name":"Alice","age":30} → Result.Ok(Person.T { name = "Alice", age = 30 })

let shape = Shape.deserialize(JacksonDeserializer.fromParser(parser))
// Reads: {"Circle":3.14} → Result.Ok(Shape.Circle(3.14))
// Reads: "None" → Result.Ok(Shape.None)
```

## TODO

### Step 1: `Builtin.stub()`
- [ ] Create `src/main/sasquach/sasquach/std/builtin.sasq` with `Builtin` module
- [ ] `stub` is a member of `Builtin`. Type checker recognizes `Builtin.stub()` calls and infers return type from the enclosing function's declared return type (no bottom type needed — just special-case this one call)
- [ ] Codegen: `Builtin.stub()` throws `InternalCompilerException` if reached (should have been replaced by derive logic)
- [ ] Test: function with `Builtin.stub()` body typechecks if return type is declared

### Step 2: Module spreads
Currently `assertStruct` in `AstBuilder` parses spreads but the `ModuleName` branch drops them — `ModuleStruct` has no `spreads` field. Also, spreads are cast to `VarReference` which fails for `..Eq.derive[T]()` (a function call).

- [ ] Change spread parsing to accept any `Expression`, not just `VarReference`
- [ ] Add `List<Expression> spreads` field to `ModuleStruct`
- [ ] Wire spreads through name resolution (`MemberScopedNameResolver` / `ModuleScopedNameResolver`)
- [ ] Wire spreads through type resolution — each spread expression resolved normally, its struct type's fields merged into module
- [ ] Test: `LiteralStruct` spreads still work (regression)
- [ ] Test: `ModuleStruct` spread with a simple expression works end-to-end

### Step 3: Stdlib `derive` members
- [ ] Add `derive` member to `Eq` module: `derive = fn[A](): { equals: fn(A, A) -> Boolean } -> Builtin.stub()`
- [ ] Add `derive` member to `ToString` module: `derive = fn[A](): { toString: fn(A) -> String } -> Builtin.stub()`
- [ ] Add `derive` member to `Hash` module: `derive = fn[A](): { hashCode: fn(A) -> Int } -> Builtin.stub()`
- [ ] Add `derive` member to `Compare` module: `derive = fn[A](): { compare: fn(A, A) -> Compare.Ordering } -> Builtin.stub()`

### Step 4: Derive pattern recognition in type resolution
When type resolution encounters a module spread whose expression is `Module.derive[T]()`:

- [ ] Recognize the pattern: spread expression is a `MemberFunctionCall` on a module's `derive` member
- [ ] Read the `derive` function's declared return type
- [ ] Instantiate type parameter `A` with the supplied type argument `T`
- [ ] Merge the instantiated return type's fields into the module (existing struct spread merge logic)
- [ ] Duplicate field detection: error if derive produces a field that already exists in the module

### Step 5: Defmod lookup + field validation
- [ ] Implement defmod resolution: given a type, find its defining module (e.g., `String` → `String` module, `Person.T` → `Person` module)
- [ ] For each field in the target type, look up defmod and check it has the required function with correct type signature
- [ ] Derive-specific error messages: "Cannot derive Eq for ...: field 'photo' has type 'Bytes' — defining module 'Bytes' does not have 'equals: fn(Bytes, Bytes) -> Boolean'"
- [ ] Signature mismatch errors: "module 'Score' has 'equals: fn(Score, Score) -> Int' but Eq requires 'equals: fn(Score, Score) -> Boolean'"

### Step 6: `DeriveDispatch` bootstrap methods
Runtime bootstrap methods in `com.pentlander.sasquach.runtime.bootstrap.DeriveDispatch`. Each receives field names, field type descriptors, and defmod class names as bootstrap args — no runtime reflection.

- [ ] `deriveEquals`: pairwise field equality via defmod's `equals`, AND results
- [ ] `deriveToString`: `"{ name: Alice, age: 30 }"` format via defmod's `toString`
- [ ] `deriveHashCode`: `result * 31 + defmod.hashCode(field)` per field
- [ ] `deriveCompare`: lexicographic field comparison via defmod's `compare`

### Step 7: Codegen — emit `invokedynamic` for derived functions
- [ ] When codegen encounters a function whose body is `Builtin.stub()` in a derive context, emit `invokedynamic` instead of the function body
- [ ] Bootstrap args: field names (`String[]`), field type descriptors (`ClassDesc[]`), defmod class names (`String[]`)
- [ ] Wire to the appropriate `DeriveDispatch` bootstrap method based on which trait is being derived

### Step 8: Enable E2E tests — struct derives
- [ ] Enable `derive_eq_struct` — Eq on struct type
- [ ] Enable `derive_toString_struct` — ToString on struct type
- [ ] Enable `derive_multiple_traits` — Eq + ToString on same module
- [ ] Enable `derive_error_fieldTypeMissingTrait` — missing trait error
- [ ] Enable `derive_error_conflictWithHandWritten` — duplicate field error

### Step 9: Sum type derives
Extend bootstrap methods and codegen to handle sum types.

- [ ] Bootstrap: same variant check + delegate to variant field comparison/toString/hash
- [ ] Different variants: return false (Eq), variant name (ToString), ordinal (Hash/Compare)
- [ ] Enable `derive_eq_sumType` — Eq on sum type

### Step 10: Generic type derives
- [ ] Derived functions for generic types take explicit trait instance params: `equals = fn[A](eqA: Eq.T[A], a: T[A], b: T[A]): Boolean`
- [ ] Bootstrap handles trait instance param dispatch
- [ ] Enable `derive_eq_genericType`

### Step 11: Serialize / Deserialize stdlib modules
- [ ] Create `Serialize` module with `type T[A]` and `derive` member
- [ ] Create `Serializer` module with `type T[E]`, `type Struct[E]`, `type Tuple[E]`, `type Seq[E]`, `type Map[E]`
- [ ] Create `Deserialize` module with `type T[A]` and `derive` member
- [ ] Create `Deserializer` module with `type T[E]`, `type FieldAccess[E]`, `type SeqAccess[E]`, `type MapAccess[E]`
- [ ] Primitive serialize/deserialize impls (String, Int, Long, Float, Double, Boolean)
- [ ] Option, List, Map serialize/deserialize impls

### Step 12: Serialize / Deserialize bootstrap + codegen
- [ ] `deriveSerialize` bootstrap: struct → `serializer.struct(name, len, body)`, sum type → variant dispatch
- [ ] `deriveDeserialize` bootstrap: struct → `deserializer.struct(name, fields, body)`, sum type → `deserializer.variant(...)`
- [ ] Codegen: emit `invokedynamic` for serialize/deserialize derived functions
- [ ] E2E tests: struct serialize/deserialize round-trip, sum type round-trip, nested structs

## Resolved questions

1. **`type T` convention**: Not needed. The type is passed explicitly as a type parameter: `..Eq.derive[T]()` vs `..Eq.derive[Config]()`.

2. **Derive dependencies**: Derives can declare requirements. E.g., `Ord.derive` requires `equals` to exist. The compiler validates after all spreads are merged — if a dependency is missing, error: "Ord.derive requires 'equals: fn(T, T) -> Boolean'. Add ..Eq.derive[T]() or define equals manually." The exact mechanism (parameter type, metadata, etc.) is TBD, but the shape is: derives declare requirements, compiler checks the final module.

3. **Derive for generic types**: `type T[A] = { value: A }` — the derived `equals` takes an explicit trait instance parameter: `equals = fn[A](eqA: Eq.T[A], a: T[A], b: T[A]): Boolean`. When modular implicits arrive, `eqA` becomes implicit. No hole dug.

4. **Duplicate field conflicts**: Compile error. If `..Eq.derive[T]()` produces `equals` and the module already has a hand-written `equals`, it's a duplicate struct field error. Same behavior as existing struct spread conflicts.

## Example: Full derived module

```sasq
// Stdlib trait modules declare derive with Builtin.stub()
Eq {
  type T[A] = { equals: fn(val1: A, val2: A) -> Boolean, .. },
  derive = fn[A](): { equals: fn(A, A) -> Boolean } -> Builtin.stub(),
  equals = fn[A](eq: T[A], val1: A, val2: A): Boolean -> eq.equals(val1, val2),
}

ToString {
  type T[A] = { toString: fn(val: A) -> String, .. },
  derive = fn[A](): { toString: fn(A) -> String } -> Builtin.stub(),
  toString = fn[A](module: T[A], val: A): String -> module.toString(val),
}

// User module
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

## Future work: User-defined derives via `comptime`

The built-in derives above are compiler-recognized patterns with hardcoded `invokedynamic` bootstrap methods. The longer-term goal is to let users write their own derives using `comptime` functions.

### `comptime` keyword

Marks functions evaluated at compile time:

```sasq
Eq {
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

### `Comptime` module

A special module (`std/Comptime`) only available inside `comptime fn` bodies. Provides type introspection:

- `Comptime.fields(value)` / `Comptime.fields(Type)` — field name/type pairs
- `Comptime.lookupModule(value)` / `Comptime.lookupModule(Type)` — resolve the module for a type (defmod now, broader search later)
- `Comptime.typeName(value)` — type name as string
- `Comptime.variants(Type)` — variant info for sum types
- `Comptime.hasFunc(module, name)` — check if a module has a function
- `Comptime.error(msg)` — halt compilation with an error message

Using `Comptime` outside a `comptime fn` is a compile error.

### What's needed

- Compiler evaluates comptime function bodies during compilation
- `Comptime.fields()` requires comptime loop unrolling (like Zig's `inline for`) since field types are heterogeneous
- With modular implicits, per-field trait dispatch simplifies to `Eq.equals(fieldA, fieldB)` — implicit resolution finds the right impl, no `lookupModule` needed
- `Comptime.error(msg)` for custom validation
- This needs real design work on how comptime evaluation interacts with name resolution and type checking
