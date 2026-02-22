# Plan: Simplify Type Checking / Unification

## How It Works Today

There are two mechanisms for comparing types, and they overlap:

### 1. `isAssignableFrom` — scattered across every Type implementation

Every type has its own `isAssignableFrom(Type other)` with structural recursion. Spread across
8 files (`BuiltinType`, `ClassType`, `FunctionType`, `StructType`, `SumType`, `ArrayType`,
`TypeVariable`, plus the default on `Type`). Each type has to know about other types it could be
compared against — e.g. `BuiltinType` special-cases `ClassType` (boxing) and `TypeVariable`
(unresolved), `ClassType` special-cases `BuiltinType`.

### 2. `TypeUnifier.unify` — centralized structural recursion + type variable resolution

Also walks type pairs structurally, but additionally resolves TypeVariables. Big switch over
every type×type combination.

### 3. `TypeVariable.resolveType` — unification logic inside the type itself

Called by `TypeUnifier.unifyTypeVariable()`, but contains its own union-find pointer swapping,
`isAssignableFrom` checks, and resolution decisions. Decision-making split across two places.

## The Problems

1. **`unify(Type, Type)` runs both paths with no early return.** It does structural unification
   (resolving type vars), then *also* calls `isAssignableFrom` which walks the same structure
   again. Both always execute.

2. **`isAssignableFrom` is on the wrong abstraction.** A comparison between two types shouldn't
   live on one side. It forces cross-type knowledge into each implementation.

3. **`TypeVariable.resolveType` makes decisions that belong in the unifier.** The type var
   checks `isAssignableFrom` internally and does union-find linking — that logic should be in
   `TypeUnifier` where all the other type comparison logic lives.

## The Plan

### Step 1: Add early return after structural unification in `unify(Type, Type)`

```java
public void unify(Type destType, Type sourceType) {
    // ... unwrap ResolvedNamedType ...

    if (destType instanceof TypeNester destParamType) {
        unify(destParamType, resolve(sourceType));
        return;  // <-- structural unification handled it
    } else if (sourceType instanceof TypeNester sourceParamType) {
        unify(sourceParamType, resolve(destType));
        return;  // <-- structural unification handled it
    }

    // Only leaf types (BuiltinType, etc.) reach here
    if (!Types.isAssignable(resolve(destType), sourceType)) {
        throw new UnificationException(destType, sourceType);
    }
}
```

**Files:** `TypeUnifier.java`
**Risk:** Low

### Step 2: Extract `isAssignableFrom` into `Types.isAssignable(Type dest, Type source)`

Create a new `Types` utility class (or add to existing `TypeUtils`) with a single static method
that handles all type×type combinations in one switch:

```java
public static boolean isAssignable(Type dest, Type source) {
    // Unwrap resolved named types
    if (dest instanceof ResolvedNamedType r) dest = r.type();
    if (source instanceof ResolvedNamedType r) source = r.type();

    // Same type
    if (dest.equals(source)) return true;

    // TypeVariable: unresolved is always compatible (actual resolution is unify's job)
    if (dest instanceof TypeVariable tv) return tv.resolvedType().map(t -> isAssignable(t, source)).orElse(true);
    if (source instanceof TypeVariable tv) return tv.resolvedType().map(t -> isAssignable(dest, t)).orElse(true);

    return switch (dest) {
        case BuiltinType b -> source instanceof ClassType ct && b.typeClass().equals(ct.typeClass());
        case ClassType ct -> classIsAssignable(ct, source);
        case FunctionType ft when source instanceof FunctionType sft -> funcIsAssignable(ft, sft);
        case StructType st when source instanceof StructType sst -> structIsAssignable(st, sst);
        case SumType st -> sumIsAssignable(st, source);
        case ArrayType at when source instanceof ArrayType sat -> isAssignable(at.elementType(), sat.elementType());
        default -> false;
    };
}
```

Then:
- Remove `isAssignableFrom` from `Type` interface (remove the default method)
- Remove all per-type `isAssignableFrom` overrides (8 implementations)
- Update all call sites to use `Types.isAssignable(dest, source)`:
  - `TypeUnifier.java` (~6 call sites)
  - `MemberScopedTypeResolver.argsMatchParamTypes` (1 call site)
  - `FunctionType.reifyTypes` (1 call site)

**Files:** New `Types.java`, then delete from `Type.java`, `BuiltinType.java`, `ClassType.java`,
`FunctionType.java`, `StructType.java`, `SumType.java`, `ArrayType.java`, `TypeVariable.java`,
`ResolvedLocalNamedType.java`, `ResolvedModuleNamedType.java`. Update `TypeUnifier.java`,
`MemberScopedTypeResolver.java`.

**Risk:** Medium. The logic is a direct extraction — same behavior, new location. The main risk
is missing a subtle cross-type interaction during the merge. Tests catch this.

### Step 3: Move resolution logic from `TypeVariable.resolveType` into `TypeUnifier`

Make `TypeVariable` a simple mutable cell:

```java
// TypeVariable.java — just data + mutation
void resolve(Type type) { inner.type = type; }
void linkTo(TypeVariable other) { this.inner = other.inner; this.context = other.context; }
Optional<Type> resolvedType() { return Optional.ofNullable(inner.type); }
```

Move all decision logic into `TypeUnifier.unifyTypeVariable`:

```java
private void unifyTypeVariable(TypeVariable typeVar, Type sourceType) {
    if (sourceType instanceof TypeVariable otherVar) {
        if (typeVar.resolvedType().isPresent() && otherVar.resolvedType().isPresent()) {
            unify(typeVar.resolvedType().get(), otherVar.resolvedType().get());
        } else if (otherVar.resolvedType().isPresent()) {
            typeVar.linkTo(otherVar);
        } else {
            otherVar.linkTo(typeVar);
        }
    } else if (typeVar.resolvedType().isPresent()) {
        if (!Types.isAssignable(typeVar.resolvedType().get(), sourceType)) {
            throw new UnificationException(typeVar, sourceType, typeVar.resolvedType().get());
        }
    } else {
        typeVar.resolve(sourceType);
    }
}
```

Delete `TypeVariable.resolveType()` (35 lines of mixed concerns → gone).

**Files:** `TypeVariable.java`, `TypeUnifier.java`
**Risk:** Medium. The union-find logic is subtle. Behavior should be identical but needs
careful testing.

## Summary

| Step | What | Risk | Payoff |
|------|------|------|--------|
| 1 | Early return in `unify` | Low | Stops double-checking every type pair |
| 2 | Extract `isAssignableFrom` → `Types.isAssignable` | Medium | One place for all type compatibility, remove method from 10 files |
| 3 | Simplify TypeVariable to dumb cell | Medium | All decision logic in TypeUnifier, delete `resolveType` |

Each step is independently testable. Step 1 is a one-line fix. Step 2 is mechanical extraction.
Step 3 is the tricky one but also where the real simplification lands.
