# Plan: Multiple Row Variables in Struct Types

## Problem

`StructType` has a single `RowModifier rowModifier` field. This means a struct type can contain at most one row variable. The type `{ ..R1, ..R2 }` (merging two unknown rows) can't be represented.

```sasq
combine = fn[R1, R2](struct1: { ..R1 }, struct2: { ..R2 }): { ..R1, ..R2 } -> {
  struct { ..struct1, ..struct2 }
}
```

This fails because the return type `{ ..R1, ..R2 }` needs two row variables.

## Current Implementation

### Data Model
- `StructType(name, typeParameters, memberTypes, rowModifier)` — single `RowModifier`
- `RowModifier` = `NamedRow(Type)` | `UnnamedRow` | `None`
- A `NamedRow` holds one `Type` (usually a `TypeVariable` that gets unified with a concrete struct)

### How Row Polymorphism Works Today
1. **Parsing**: `{ foo: Int, ..R }` → `StructTypeNode` with fields + `RowModifier.NamedRow(R)`
2. **Name resolution**: Row type name `R` resolved to a type parameter
3. **Type resolution**: When `fn[R](s: { foo: Int, ..R })` is called with `{ foo: 1, bar: 2 }`, the unifier matches known fields (`foo`), collects remaining fields (`bar`), and resolves the row variable `R` to `{ bar: Int }`
4. **Unification** (`TypeUnifier.unify`): For struct-vs-struct, matched fields are unified and removed. Remaining source fields are bundled into a synthetic `StructType` and unified with the dest's row variable (and vice versa)
5. **Resolution** (`TypeUnifier.resolve`): When resolving a `StructType` with a `NamedRow`, the resolved row variable's fields are merged into the struct's field map
6. **Codegen**: Row structs use `StructBase` (dynamic dispatch) instead of generated classes. Spread uses `invokedynamic` with `bootstrapSpread`

### Where Single Row Var is Assumed
- `StructType.rowModifier` — single field
- `StructTypeNode.rowModifier` — single field (AST)
- `TypeUnifier.resolve` — checks `instanceof NamedRow`, merges one row's fields
- `TypeUnifier.unify` — leftover fields go to one dest row var OR one source row var
- `NamedTypeResolver.resolveNestedTypes` — switches on single `rowModifier`
- `StructType.isRow()` — checks single modifier
- `StructType.toPrettyString()` — prints single row
- `StructType.classDesc()` — uses `isRow()` to decide `StructBase` vs generated class

## Design

### Change: `rowModifier` → `rowModifiers`

Replace `RowModifier rowModifier` with `List<RowModifier> rowModifiers` (only `NamedRow` and `UnnamedRow`; empty list = `None`).

**Why a list, not two optional fields?** The `combine` pattern generalizes: `fn[R1, R2, R3](...)` could produce `{ ..R1, ..R2, ..R3 }`. A list handles any arity.

### Data Model Changes

```java
// StructType.java
public record StructType(StructName name, List<TypeParameter> typeParameters,
                         SequencedMap<UnqualifiedName, Type> memberTypes,
                         List<RowModifier> rowModifiers) implements ... {

  // Convenience for common case
  public StructType(StructName name, SequencedMap<UnqualifiedName, Type> fieldTypes) {
    this(name, List.of(), fieldTypes, List.of());
  }

  public boolean isRow() {
    return !rowModifiers.isEmpty();
  }
}

// RowModifier simplifies to just two cases (None eliminated)
public sealed interface RowModifier {
  record NamedRow(Type type) implements RowModifier {}
  // UnnamedRow stays as singleton
}
```

Same change for `StructTypeNode.RowModifier` on the AST side.

### Parser/AstBuilder Changes

**StructTypeNode parsing** (AstBuilder line ~541): Currently overwrites a single `rowModifier` variable. Change to collect into a `List<RowModifier>`. Multiple `..R1, ..R2` spreads in a type are already syntactically valid (they're `STRUCT_TYPE_SPREAD` nodes in the loop) — the code just discards all but the last.

### TypeUnifier Changes

**`resolve` method**: Iterate over all `rowModifiers` instead of checking one. Each resolved `NamedRow` contributes its fields to the merged field map.

```java
case StructType structType -> {
  var fieldTypes = new LinkedHashMap<>(structType.memberTypes());
  structType.memberTypes().forEach((name, fieldType) ->
      fieldTypes.put(name, resolve(fieldType)));

  for (var mod : structType.rowModifiers()) {
    if (mod instanceof NamedRow(TypeVariable typeVar)) {
      typeVar.resolvedType().flatMap(Types::asStructType)
          .ifPresent(rowStruct -> rowStruct.memberTypes()
              .forEach((name, fieldType) -> fieldTypes.put(name, resolve(fieldType))));
    }
  }
  yield new StructType(structType.name(), structType.typeParameters(),
      fieldTypes, structType.rowModifiers());
}
```

**`unify` method** (struct-vs-struct case): After matching known fields, leftover fields from the source need to be distributed to the dest's row variables. With one row var this was trivial. With multiple, the semantics are:

- If the **dest** has multiple named rows, leftover source fields can't be unambiguously assigned. But in practice, the dest rows are already partially resolved from parameter unification. The return type `{ ..R1, ..R2 }` will have `R1` and `R2` already resolved by the time we need to check the return type against usage.
- The key insight: row variables in a return type like `{ ..R1, ..R2 }` are resolved *transitively* from parameter positions. `R1` is resolved when `struct1: { ..R1 }` unifies with an arg, and `R2` from `struct2: { ..R2 }`. By the time we resolve the return type, both `R1` and `R2` are concrete — they're just merged.
- The unifier doesn't need to "split" leftover fields across multiple rows. Each row var is resolved independently from its parameter position.

So the unify change is minimal: iterate the list instead of checking one.

```java
// After matching and removing common fields:
if (!sourceFieldTypes.isEmpty()) {
  for (var mod : destStructType.rowModifiers()) {
    if (mod instanceof NamedRow(TypeVariable typeVar)) {
      var structType = StructType.synthetic(sourceFieldTypes);
      unifyTypeVariable(typeVar, structType);
      break; // first unresolved row var gets the leftovers
    }
  }
}
```

### NamedTypeResolver Changes

Switch on list iteration instead of single modifier. Straightforward — just loop.

### StructType Utility Methods

- `isRow()` → `!rowModifiers.isEmpty()`
- `toPrettyString()` → join all row modifiers
- `classDesc()` → same logic (any row → `StructBase`)

## Steps

1. **Change `StructType`**: `rowModifier` → `rowModifiers: List<RowModifier>`. Remove `None` variant. Update all constructors, `isRow()`, `toPrettyString()`, `classDesc()`.
2. **Change `StructTypeNode`**: Same change on AST side. Update AstBuilder to collect list.
3. **Update `TypeUnifier.resolve`**: Loop over row modifiers.
4. **Update `TypeUnifier.unify`**: Loop over row modifiers for leftover field assignment.
5. **Update `NamedTypeResolver`**: Loop instead of switch on single modifier.
6. **Update remaining callers**: `ClassGenerator`, any other `RowModifier` references. Compiler-error driven.
7. **Enable test**: Remove `@Disabled` from `genericRow_combine`.
8. **Add edge case tests**: Single row (regression), empty struct spread, spread with known fields + row.

## Risk

Low-medium. The change is mostly mechanical (single → list), with the interesting part being the unifier. The key invariant is that multiple row vars in a return type are always resolved from parameter positions before the return type is checked — this is naturally how HM-style inference works with row polymorphism.

### Field Conflict Detection

When multiple rows are resolved and merged, two rows may contribute the same field name. The `LinkedHashMap.put` merge would silently pick one — that's unsound.

**Fix**: After resolving all row modifiers in `TypeUnifier.resolve`, check for duplicate field names between the original `memberTypes` and each row's contributed fields (and across rows). If a duplicate is found:
- Same type → allow (idempotent merge)
- Different types → compile error: "Field 'foo' has conflicting types: Int (from R1) vs String (from R2)"

This is a validation check in `resolve`, not a change to the unification algorithm.

## Non-goals

- Row concatenation *constraints* (e.g., asserting `R1` and `R2` are disjoint at the definition site) — not needed; conflicts are caught at call sites when rows are concrete
