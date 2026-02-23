# Plan: Module Derives

## Overview

Add a `derive` mechanism that automatically generates trait functions (Eq, ToString, Hash, etc.) for modules based on their type definitions. Uses the existing type system (row polymorphism + generics) for compile-time type computation and `invokedynamic`/reflection for runtime implementation.

**Key insight:** The compiler only needs to know what functions are added and their types. The actual implementation uses runtime reflection over `StructBase` fields and dispatches to each field's home module. You only pay for what you use.

## Syntax

Derives use struct spread with comptime function calls — no new keyword needed:

```sasq
Person {
  type T = { name: String, age: Int },
  ..Eq.derive[T](),
  ..ToString.derive[T](),
}
```

`Eq.derive[T]()` is a comptime function call that returns a struct with the derived functions. `..` spreads those functions into the module. The compiler reads the return type to know what's added. At runtime, the functions use `invokedynamic`/reflection.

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
       field 'photo' has type 'Bytes' whose module does not have
       'equals: fn(Bytes, Bytes) -> Boolean'
 5 │  ..Eq.derive[T](),
   ╰  ^^^^^^^^^^^^^^^^
```

This is just special-cased error formatting — the type system reports a normal unification/assignability failure, and the error renderer recognizes the derive context.

## Derive function convention

Each derivable trait module exposes a `derive` member whose type signature tells the compiler what to add:

```sasq
Eq {
  type T[A] = { equals: fn(val1: A, val2: A) -> Boolean, .. },

  // The return type is what gets merged into the deriving module
  derive = comptime fn[A](): { equals: fn(A, A) -> Boolean },

  // existing functions...
  equals = fn[A](eq: T[A], val1: A, val2: A): Boolean -> eq.equals(val1, val2),
}

ToString {
  type T[A] = { toString: fn(val: A) -> String, .. },

  derive = comptime fn[A](): { toString: fn(A) -> String },

  toString = fn[A](module: T[A], val: A): String -> module.toString(val),
}

Hash {
  type T[A] = { hashCode: fn(val: A) -> Int, .. },

  derive = comptime fn[A](): { hashCode: fn(A) -> Int },
}
```

The `derive` member is a `comptime fn` — the compiler reads its return type but doesn't evaluate the body (yet). The type parameter `A` gets instantiated with the deriving module's `type T`.

## Compile-time behavior

When the compiler sees `derive Eq` on a module with `type T = { name: String, age: Int }`:

1. **Look up `Eq.derive`** in the imported/available modules
2. **Read its type**: `comptime fn[A](): { equals: fn(A, A) -> Boolean }`
3. **Instantiate** `A` with the module's `T`: return type becomes `{ equals: fn({ name: String, age: Int }, { name: String, age: Int }) -> Boolean }`
4. **Merge** the return type's fields into the module's type
5. **Validate field types**: For each field in `T`, check that the field's home module satisfies the trait. For `name: String`, check that the `String` module has `equals: fn(String, String) -> Boolean`. For `age: Int`, check that `Int` has it.
6. **Emit**: Add the derived function as a module member backed by `invokedynamic`

### Field type validation

For `derive Eq` on `{ name: String, age: Int }`:
- Look up `String` module → has `equals: fn(String, String) -> Boolean` ✓
- Look up `Int` module → has `equals: fn(Int, Int) -> Boolean` ✓

If a field type's home module doesn't satisfy the trait:
```
error: Cannot derive Eq for type '{ name: String, photo: Bytes }':
       field 'photo' has type 'Bytes' whose module does not have 'equals: fn(Bytes, Bytes) -> Boolean'
```

### Home module resolution

For a field of type `X`, the "home module" is resolved by:
1. **Convention**: Module with the same name as the type (`String` → `String` module, `Int` → `Int` module)
2. **Future (modular implicits)**: Search path includes the home module automatically, plus any explicitly imported implementations

## Runtime behavior

Derived functions use `invokedynamic` with bootstrap methods that do the work via reflection.

### Bootstrap: `deriveEquals`

```java
// In runtime bootstrap class
public static CallSite deriveEquals(Lookup caller, String name, MethodType type,
                                     String[] fieldNames, String[] fieldModules) {
    // Generate a method handle that:
    // 1. For each field, extracts the field from both structs
    // 2. Calls fieldModule.equals(fieldA, fieldB) on each pair
    // 3. ANDs all results together
}
```

The compiler emits an `invokedynamic` call with:
- The field names as bootstrap args
- The home module class names as bootstrap args
- The bootstrap method assembles the comparison at first call, then the `CallSite` is linked and subsequent calls are fast

### Bootstrap: `deriveToString`

```java
public static CallSite deriveToString(Lookup caller, String name, MethodType type,
                                       String[] fieldNames, String[] fieldModules) {
    // Generate a method handle that:
    // 1. Starts with "{ "
    // 2. For each field, appends "fieldName: " + fieldModule.toString(fieldValue)
    // 3. Ends with " }"
}
```

### StructBase advantage

Row-polymorphic structs already use `StructBase` at runtime, which stores fields in a `Map<String, Object>`. The bootstrap methods can use this to iterate fields generically. For named struct types (non-row), the bootstrap can use generated accessor methods or fall back to field reflection.

### Sum type dispatch

For sum types, the bootstrap:
1. Checks if both values are the same variant (same runtime class)
2. If same variant, delegates to the variant's field comparison
3. If different variants, returns false (for Eq) or variant name (for ToString)

## Implementation phases

### Phase 1: `comptime` functions + derive infrastructure

**Parser:**
- Add `comptime` as a keyword
- `comptime fn[A](): ReturnType` parses as a function marked comptime
- No new derive-specific syntax — uses existing struct spread

**Name resolution:**
- Comptime function calls resolved normally
- The spread `..Eq.derive[T]()` is already handled as struct spread + function call

**Type resolution:**
- Comptime function calls: read the return type, instantiate type parameters
- `Eq.derive[{ name: String, age: Int }]()` → return type `{ equals: fn(...) -> Boolean }`
- Struct spread merges the return type's fields into the module (existing logic)
- Validate field types: for each field in `T`, check home module satisfies the trait

**Codegen:**
- Comptime functions that return structs with functions: emit the function bodies
- For derive specifically, function bodies use `invokedynamic`
- Bootstrap methods in `com.pentlander.sasquach.runtime.bootstrap.DeriveDispatch`
- Bootstrap args: field names, field type module class names

**Stdlib:**
- Add `derive` member to `Eq`, `ToString`, `Hash` modules
- Body uses runtime helpers that dispatch via invokedynamic/reflection

**Tests:**
- `..Eq.derive[T]()` on struct type → `equals` works
- `..ToString.derive[T]()` on struct type → `toString` works
- Derive on sum type → match-based equality
- Multiple derives spread → all functions present
- Error: field type missing trait → clear error message

### Phase 2: General comptime evaluation

- Compiler can evaluate comptime function bodies during compilation
- `getFieldValues`, `typeof`, and other comptime intrinsics
- Users write fully custom derives (e.g., serialization)
- This phase is separate and can be planned later

## Resolved questions

1. **`type T` convention**: Not needed. The type is passed explicitly as a type parameter: `..Eq.derive[T]()` vs `..Eq.derive[Config]()`.

2. **Derive ordering and dependencies**: Derives are independent. If Ord needs Eq, `Ord.derive` returns both `equals` and `compare` — use `..Ord.derive[T]()` alone. If you also spread `Eq.derive`, you get a duplicate field error (#4).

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
