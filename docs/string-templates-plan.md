# String Templates — Implementation Plan

## Overview

String template literals (`"foo ${expr} bar"`) are **polymorphic** — their type is determined by context. When the expected type is `String`, the compiler generates efficient string concatenation. When the expected type is something else (e.g. `Sql.Query`, `Html`), the compiler generates calls to a **template processor protocol** defined by the target type's module.

The template processor uses a **visitor pattern** (like `Serializer`) with methods per builtin type. For non-builtin types, the compiler uses the same **provider module lookup** as derive to find conversion functions.

## Design

### Template Processor Protocol

The target module defines a processor struct with methods for each builtin type, plus `part` for literal string fragments and `build` to produce the final result:

```
TemplateProcessor {
  type T[Builder, R] = {
    new: fn() -> Builder,
    part: fn(builder: Builder, literal: String) -> Builder,
    bool: fn(builder: Builder, value: Boolean) -> Builder,
    int: fn(builder: Builder, value: Int) -> Builder,
    string: fn(builder: Builder, value: String) -> Builder,
    build: fn(builder: Builder) -> R,
    ..
  },
}
```

### Compiler Desugaring

Given `"hello ${name}, age ${age}"`:

**When expected type is `String`** (or no context — `String` is the default):
```
// Emits invokedynamic with StringConcatFactory
// All interpolated values must be String-typed or have a ToString provider
StringConcatFactory("hello \1, age \1", name, Int.toString(age))
```

**When expected type is `Sql.Query`**:
```
// Compiler finds Sql.processor (a TemplateProcessor.T[Sql.Builder, Sql.Query])
// For each part/value, dispatches to the right method based on type:
let b = Sql.processor.new()
let b = Sql.processor.part(b, "hello ")
let b = Sql.processor.string(b, name)     // name: String → .string
let b = Sql.processor.part(b, ", age ")
let b = Sql.processor.int(b, age)         // age: Int → .int
Sql.processor.build(b)
```

### Non-Builtin Value Types

Non-builtin types in template interpolations are a **compile error**. The user must convert manually at the call site:

```
// Error: cannot interpolate 'Person.T' — convert manually
"hello ${person}"

// OK: extract a builtin field
"hello ${person.name}"

// OK: explicit conversion
"hello ${Person.toString(person)}"
```

**Rationale:** Automatically finding a conversion for non-builtins requires type-based member lookup ("scan a module for a member whose type unifies with `TargetModule.Encode[ValueType]`"). This is the same fundamental problem as implicit/type class resolution — derive, template dispatch, and implicits all need "given a type-level query, find a value that satisfies it." Rather than solving this ad-hoc for templates, it should be solved once as a general implicit resolution mechanism. When that lands, non-builtin template interpolation becomes just another use of it.

The target module would define a conversion type:
```
Sql {
  type Encode[A] = { encode: fn(builder: Builder, value: A) -> Builder },
}
```

And the value module would provide an implementation:
```
Person {
  type T = { name: String, age: Int },
  sqlEncode: Sql.Encode[T] = struct {
    encode = fn(b, person) -> b |> Sql.processor.int(person.age),
  },
}
```

The compiler would resolve by type (not name), finding members whose type unifies with `TargetModule.Encode[ValueType]`. This is deferred to the implicits design.

### Example: SQL Module

```
Sql {
  type Param = | IntParam(Int) | StringParam(String) | BoolParam(Boolean),
  type Query = { sql: String, params: List.T[Param] },

  type Builder = { parts: Ref.T[List.T[String]], params: Ref.T[List.T[Param]] },

  processor = fn(): TemplateProcessor.T[Builder, Query] -> struct {
    new = fn() -> Builder {
      parts = Ref.new(List.new()),
      params = Ref.new(List.new()),
    },
    part = fn(b: Builder, literal: String) -> {
      Ref.map(b.parts, fn(p) -> List.conj(p, literal))
      b
    },
    int = fn(b: Builder, value: Int) -> {
      Ref.map(b.parts, fn(p) -> List.conj(p, "?"))
      Ref.map(b.params, fn(p) -> List.conj(p, IntParam(value)))
      b
    },
    string = fn(b: Builder, value: String) -> {
      Ref.map(b.parts, fn(p) -> List.conj(p, "?"))
      Ref.map(b.params, fn(p) -> List.conj(p, StringParam(value)))
      b
    },
    bool = fn(b: Builder, value: Boolean) -> {
      Ref.map(b.parts, fn(p) -> List.conj(p, "?"))
      Ref.map(b.params, fn(p) -> List.conj(p, BoolParam(value)))
      b
    },
    build = fn(b: Builder) -> Query {
      sql = joinParts(Ref.get(b.parts)),
      params = Ref.get(b.params),
    },
  },

  execute = fn(conn: Connection, query: Query): Result.T[ResultSet, Error] -> ...
}
```

Usage:
```
// Type inferred as Sql.Query from execute's parameter type
Sql.execute(conn, "SELECT * FROM users WHERE id = ${userId} AND name = ${name}")
```

## Implementation Phases

### Phase 1: String Interpolation (produces `String`)

The minimal useful feature. Template literals always produce `String`. Interpolated expressions must be `String`-typed. No processor protocol, no provider lookup — just efficient concatenation.

#### Phase 1a: Scanner

**File: `Scanner.java`**

Modify `addString()` to detect `${` inside string literals. When found, emit a sequence of tokens that bracket the interpolation:

- Add token types: `STRING_START`, `STRING_MID`, `STRING_END` (or reuse `STRING` with a flag)
- `"hello ${name}, age ${age} end"` produces:
  ```
  STRING_START("hello ")
  <tokens for name>
  STRING_MID(", age ")
  <tokens for age>
  STRING_END(" end")
  ```
- Strings without `${}` still emit a plain `STRING` token (no change to existing behavior)

**Implementation approach:**
- When `addString()` encounters `${`, emit `STRING_START` with the text so far, then return to the main `scanTokens()` loop
- Track interpolation state with a depth counter (for nested `{}` inside expressions)
- When the matching `}` is found, continue scanning the string, emitting `STRING_MID` for subsequent segments
- The final segment (after last `}` to closing `"`) emits `STRING_END`
- Need brace-depth tracking: if the interpolated expression contains `{ }` (blocks, structs), don't end the interpolation at the inner `}`

**New token types:**
```java
// In TokenType enum:
STRING_START,  // "hello ${  — opening segment of interpolated string
STRING_MID,    // }, age ${  — middle segment between interpolations
STRING_END,    // } end"    — closing segment of interpolated string
```

#### Phase 1b: Parser

**File: `SasquachParser.java`**

Add `STRING_START` as an expression start in `atExprDelimitedStart()` and `exprDelimited()`.

When `STRING_START` is encountered:
1. Open a mark
2. Consume `STRING_START` (literal part)
3. Parse an expression (recursive `expr()` call)
4. Expect `STRING_MID` or `STRING_END`
5. If `STRING_MID`, consume it (literal part) and go to step 3
6. If `STRING_END`, consume it (literal part)
7. Close mark as `EXPR_STRING_TEMPLATE`

**New tree kind:**
```java
// In TreeKind enum:
EXPR_STRING_TEMPLATE,
```

**File: `AstBuilder.java`**

Handle `TreeKind.EXPR_STRING_TEMPLATE`: collect alternating string literal parts and expression children into a new AST node.

#### Phase 1c: AST Node

**New file: `ast/expression/StringTemplate.java`**

```java
public record StringTemplate(
    List<String> parts,           // n+1 literal segments (can be empty strings)
    List<Expression> expressions, // n interpolated expressions
    Range range
) implements Expression {
    // parts.size() == expressions.size() + 1
    // "hello ${name}, age ${age} end" →
    //   parts: ["hello ", ", age ", " end"]
    //   expressions: [name, age]
}
```

#### Phase 1d: Type Resolution

**File: `MemberScopedTypeResolver.java`**

Add a case for `StringTemplate` in the `infer` method:
1. Infer the type of each interpolated expression
2. Unify each expression's type with `BuiltinType.STRING`
3. If unification fails, report error: `"Interpolated expression must be String, got 'Int'. Use Int.toString(value) to convert."`
4. Return type: `BuiltinType.STRING`

Also add a case in the `check` method:
- When expected type is `String`: same as infer (each expression must be String)
- When expected type is anything else: **error for now** (phase 2 enables non-String targets)

#### Phase 1e: Typed AST Node

**New file: `tast/expression/TStringTemplate.java`**

```java
public record TStringTemplate(
    List<String> parts,
    List<TypedExpression> expressions,
    Type type,    // BuiltinType.STRING in phase 1
    Range range
) implements TypedExpression {}
```

#### Phase 1f: Code Generation

**File: `ExpressionGenerator.java`**

Add a case for `TStringTemplate` in the `generate` method.

**Strategy: `invokedynamic` with `StringConcatFactory`** (what `javac` uses for `+` on strings):

```java
case TStringTemplate(var parts, var exprs, _, _) -> {
    // Build the recipe string: "hello \1, age \1 end"
    // \1 is the placeholder for each interpolated value
    var recipe = new StringBuilder();
    for (int i = 0; i < parts.size(); i++) {
        recipe.append(parts.get(i));
        if (i < exprs.size()) {
            recipe.append('\1');  // StringConcatFactory placeholder
        }
    }

    // Generate code to push each interpolated expression onto the stack
    for (var expr : exprs) {
        generate(expr);
    }

    // Emit invokedynamic to StringConcatFactory.makeConcatWithConstants
    cob.invokedynamic(DynamicCallSiteDesc.of(
        MethodHandleDesc.ofMethod(
            DirectMethodHandleDesc.Kind.STATIC,
            ClassDesc.of("java.lang.invoke.StringConcatFactory"),
            "makeConcatWithConstants",
            MethodTypeDesc.of(
                ClassDesc.of("java.lang.invoke.CallSite"),
                ClassDesc.of("java.lang.invoke.MethodHandles$Lookup"),
                ClassDesc.of("java.lang.String"),
                ClassDesc.of("java.lang.invoke.MethodType"),
                ClassDesc.of("java.lang.String"),  // recipe
                ClassDesc.ofDescriptor("[Ljava/lang/Object;")  // constants
            )),
        "makeConcatWithConstants",
        MethodTypeDesc.of(
            ClassDesc.of("java.lang.String"),
            // One String param per interpolated expression
            exprs.stream().map(_ -> ClassDesc.of("java.lang.String")).toArray(ClassDesc[]::new)
        ),
        recipe.toString()
    ));
}
```

This is maximally efficient — the JVM optimizes the concatenation strategy at runtime (philosophy #6: mechanical sympathy). No intermediate `StringBuilder`, no temporary strings.

#### Phase 1g: Name Resolution

**File: `MemberScopedNameResolver.java`**

Add a case for `StringTemplate` to recurse into each interpolated expression for name resolution.

#### Phase 1h: AST Validation

**File: `AstValidator.java`**

Add a case for `StringTemplate` to validate each interpolated expression.

#### Phase 1: Testing

Add E2E tests:
- Simple interpolation: `"hello ${name}"` → `"hello world"`
- Multiple interpolations: `"${a} and ${b}"` → `"foo and bar"`
- Empty segments: `"${a}${b}"` → adjacent interpolations
- No interpolation: `"hello"` → still works as plain string (regression)
- Expressions in interpolation: `"${String.concat(a, b)}"` → expression, not just variables
- Nested braces: `"${if cond { a } else { b }}"` → block inside interpolation
- Type error: `"${42}"` → error saying Int isn't String
- Type error: `"${true}"` → error saying Boolean isn't String

---

### Phase 2: Template Processor Protocol (Non-String Targets)

Enable template literals to produce types other than `String` by using a visitor-style processor, analogous to `Serializer`.

#### Phase 2a: Define TemplateProcessor Type

Add to stdlib:
```
TemplateProcessor {
  type T[Builder, R] = {
    new: fn() -> Builder,
    part: fn(builder: Builder, literal: String) -> Builder,
    bool: fn(builder: Builder, value: Boolean) -> Builder,
    int: fn(builder: Builder, value: Int) -> Builder,
    string: fn(builder: Builder, value: String) -> Builder,
    build: fn(builder: Builder) -> R,
    ..
  },
}
```

#### Phase 2b: Processor Resolution

When the expected type `R` is not `String`, the compiler needs to find the processor. Convention: the target type's **sibling module** exports a `processor` value of type `TemplateProcessor.T[_, R]`.

Resolution steps:
1. Expected type is `R` (e.g. `Sql.Query`)
2. Find the module that defines `R` (e.g. `Sql`)
3. Look for a member `processor` in that module
4. Verify its type is `TemplateProcessor.T[Builder, R]` for some `Builder`
5. If not found → compile error: `"Type 'Sql.Query' cannot be used as a template target — module 'Sql' has no 'processor' implementing TemplateProcessor"`

#### Phase 2c: Non-Builtin Value Dispatch

Non-builtin types are a **compile error** in template interpolations, same as phase 1. The user must convert manually to a builtin type at the call site.

Automatic non-builtin dispatch (where the value module provides a conversion like `Sql.Encode[Person.T]`) requires type-based member lookup — scanning a module for a member whose type unifies with a query type. This is the same problem as implicit/type class resolution, and should be solved once as a general mechanism rather than special-cased here. See the "Non-Builtin Value Types" section above.

#### Phase 2d: Type Resolution Changes

Extend `check` in `MemberScopedTypeResolver`:
- When expected type is non-String and a `StringTemplate` expression is encountered:
  1. Resolve the processor for the expected type
  2. For each interpolated expression, determine which processor method to call based on the expression's type
  3. For builtins → direct dispatch to `processor.int`, `processor.string`, etc.
  4. For non-builtins → look up provider module conversion, then dispatch to `processor.string`
  5. Produce a `TStringTemplate` with target type `R` and per-expression dispatch info

#### Phase 2e: Code Generation Changes

When `TStringTemplate.type()` is not `String`:
1. Get the processor (invoke the module's `processor` function or load the processor field)
2. Call `processor.new()` to create the builder
3. For each literal part: call `processor.part(builder, literal)`
4. For each interpolated value: call the appropriate `processor.{type}(builder, value)` method
5. Call `processor.build(builder)` to produce the final result

This generates a chain of struct method calls — uses the existing `invokedynamic` struct dispatch machinery.

#### Phase 2f: Testing

- `Sql.execute(conn, "SELECT * WHERE id = ${id}")` → produces `Sql.Query` with parameterized SQL
- `let q: Sql.Query = "SELECT ${col} FROM ${table}"` → explicit annotation works
- Type error: `let x: Sql.Query = "hello ${myPerson}"` → error if Person has no conversion
- Type error: `let x: UnknownType = "hello"` → error if UnknownType has no processor

---

## Summary of Files Changed Per Phase

### Phase 1 (String interpolation → String)
| File | Change |
|---|---|
| `Scanner.java` | Detect `${` in strings, emit `STRING_START`/`STRING_MID`/`STRING_END` tokens, brace-depth tracking |
| `Parser.TreeKind` | Add `EXPR_STRING_TEMPLATE` |
| `SasquachParser.java` | Parse template expression sequences |
| `AstBuilder.java` | Build `StringTemplate` AST node from tree |
| **new** `ast/expression/StringTemplate.java` | AST node: `parts: List<String>`, `expressions: List<Expression>` |
| `MemberScopedNameResolver.java` | Recurse into template expressions |
| `AstValidator.java` | Validate template expressions |
| `MemberScopedTypeResolver.java` | Type-check: each expression must be `String`, result is `String` |
| **new** `tast/expression/TStringTemplate.java` | Typed AST node |
| `ExpressionGenerator.java` | Emit `invokedynamic` to `StringConcatFactory` |
| E2E tests | Happy path, error cases, nested expressions |

### Phase 2 (Template processor protocol)
| File | Change |
|---|---|
| **new** `std/TemplateProcessor.sasq` (or in `std.sasq`) | `TemplateProcessor.T[Builder, R]` type definition |
| `MemberScopedTypeResolver.java` | Processor resolution, per-value builtin dispatch based on expected type. Non-builtins are compile errors. |
| `tast/expression/TStringTemplate.java` | Add processor reference and per-expression dispatch info |
| `ExpressionGenerator.java` | Generate processor call chain instead of `StringConcatFactory` |
| E2E tests | SQL-like processor, custom template types, non-builtin error cases |

### Future: Non-Builtin Template Dispatch (deferred to implicits)
| File | Change |
|---|---|
| General implicit resolution mechanism | Type-based member lookup: scan module for member unifying with `Target.Encode[ValueType]` |
| `MemberScopedTypeResolver.java` | Relax non-builtin compile error → use implicit resolution to find conversion |
| E2E tests | Non-builtin types with Encode implementations across multiple target types |
