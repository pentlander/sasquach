# Plan: TypeVariable Factory

## Current State

`TypeVariable` is created via `new TypeVariable(name, level, context)` in two places inside
`MemberScopedTypeResolver`:

1. **`typeVariable()` helper (line 143)** — creates a type var, adds it to `typeVars` list.
   Used for Sasquach generic functions (e.g. `fn[A](x: A) -> ...`).

2. **`executableTypeParams()` (line 865)** — creates type vars for Java interop generics.
   These get added to `typeVars` via `typeVars.addAll(...)` on line 893, but only when a
   matching overload is found.

After resolving a **named function** (`checkFunc`), the resolver iterates `typeVars` and reports
an error for any that remain unresolved. But `checkField` skips this check entirely.

## Problems

1. **Nothing prevents creating a TypeVariable outside the factory.** If someone adds a third
   call site with `new TypeVariable(...)` and forgets to add it to `typeVars`, the unresolved
   check silently misses it.

2. **`checkField` never validates type vars.** A field like `foo = someGenericExpr()` could
   leave type variables unresolved with no error.

3. **The `stackTrace` field on TypeVariable** is a debugging crutch — it captures
   `Thread.currentThread().getStackTrace()` on every creation and every resolution. This
   is expensive and suggests the tracking is ad-hoc.

## Proposed Change

### Step 1: Make TypeVariable constructor package-private, add factory on MemberScopedTypeResolver

Make `TypeVariable`'s constructor package-private (it's already in the `type` package along with
`MemberScopedTypeResolver`). All creation goes through `typeVariable()`:

```java
// TypeVariable.java
TypeVariable(String name, int level, Node context) { ... }  // package-private

// MemberScopedTypeResolver.java — already exists, no change needed
private TypeVariable typeVariable(String name, Node context) {
    int level = typeVarNum.getAndIncrement();
    var typeVar = new TypeVariable(name, level, context);
    typeVars.add(typeVar);
    return typeVar;
}
```

Update `executableTypeParams` to call `typeVariable()` instead of `new TypeVariable(...)`,
removing the separate `typeVars.addAll(...)` call.

### Step 2: Add unresolved check to `checkField`

```java
public TypeResolutionResult checkField(Field field) {
    nodeResolving = field;
    var type = infer(field.value());
    checkUnresolvedTypeVars();  // <-- add this
    var typedField = new TField(field.id(), type);
    return TypeResolutionResult.ofTypedMember(typedField, errors());
}
```

Extract the existing loop in `checkFunc` into a shared `checkUnresolvedTypeVars()` method.

### Step 3: Remove `stackTrace` field from TypeVariable

The factory + `typeVars` list makes it traceable which resolver created which type var.
The `stackTrace` field is no longer needed.

## Files Changed

- **`TypeVariable.java`** — make constructor package-private, remove `stackTrace` field
- **`MemberScopedTypeResolver.java`** — route `executableTypeParams` through `typeVariable()`,
  extract `checkUnresolvedTypeVars()`, add check to `checkField`

## Risk

Low. The constructor visibility change will cause a compile error if any other package tries
`new TypeVariable(...)`, which is the point. The `checkField` validation might surface
pre-existing bugs where field inference leaves type vars dangling — that's a feature, not a risk.
