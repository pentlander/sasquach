# Plan: Stability & Correctness Fixes

## Bugs

### 1. `Iterator.zip` type variable collision
**File:** `src/main/sasquach/sasquach/std/std.sasq` (Iterator.zip)
**Symptom:** Comment says "item and otherItem's types are resolved to A, when only the first should be A." Two type vars named `A` from different generic function scopes (`next(iter)` returning `A` and `next(otherIter)` returning `B`) collide during inference.
**Impact:** `zip` probably produces wrong types at runtime. The workaround uses `Option.isSome`/`Option.unwrap` instead of pattern matching.
**Fix:** Debug type resolution for nested generic calls with same-named type params. Likely the `convertUniversals` mapping doesn't scope type vars per call site — they share a name `A` and get unified when they shouldn't.
**Test:** Enable pattern-matching version of zip, write e2e test: `Iterator.zip([1,2], ["a","b"])` → `[(1,"a"), (2,"b")]`.

### 2. Member function call may pass wrong type (converted vs unconverted)
**File:** `MemberScopedTypeResolver.java:725`
**Symptom:** `funcType, // TODO I think this needs to be the unconverted type. Add a test`
**Impact:** When calling a function on a struct that has universal type params, the `TBasicFunctionCall` may store the converted (concrete) function type instead of the original polymorphic type. Could cause wrong codegen for subsequent calls.
**Fix:** Determine whether `funcType` or `fieldFuncType` should be passed. Write a test with a generic struct function called with different types to see if codegen is correct.
**Test:** Struct with generic method, call it twice with different types in same scope.

### 3. Foreign field access is broken
**File:** `BasicsE2ETest.java:163` — `@Disabled("Is broken and hasn't been needed yet")`
**Symptom:** `box#i` (accessing a field on a foreign Java object) doesn't work.
**Impact:** Can't read public fields from Java classes. Only methods work.
**Fix:** Debug the `resolveForeignFieldAccess` path. Name resolution works (test for it exists), so likely a type resolution or codegen issue.
**Test:** Un-disable the existing test, fix until it passes.

### 4. Labeled args not implemented in new parser
**File:** `FunctionCallE2ETest.java:12` — `@Disabled("Not implemented in the new parser yet")`
**Symptom:** `sub(num=7, by=3)` syntax doesn't parse.
**Impact:** Feature gap — labeled args are defined in the language but can't be used.
**Fix:** Add labeled arg parsing in `SasquachParser`. The type checker already handles them (`LabeledMap`, `checkFuncArgs`).
**Test:** Un-disable `FunctionCallE2ETest`, fix until all pass.

## Dead code / incorrect guards

### 5. `TypeNodeNameResolver` dead branch
**File:** `TypeNodeNameResolver.java:117-118`
```java
} else if (typeParam.isPresent()) {
    // TODO remove branch
    throw new IllegalStateException();
}
```
**Impact:** If this IS reachable, it crashes the compiler instead of producing an error. If it's NOT reachable, it's dead code that confuses readers.
**Fix:** Add a test that would exercise this path (type param name matching a type alias). If unreachable, delete the branch. If reachable, produce a proper error.

### 6. Pipe operator precedence hack
**File:** `SasquachParser.java:377-378`
```java
// TODO remove this hack
if (this == PIPE && other == PIPE) return true;
```
**Impact:** Pipe chains (`a |> b() |> c()`) rely on this hack for left-to-right associativity.
**Fix:** Pipe should be left-associative at its precedence level. The `higherPrecedenceThan` method only handles strict ordering — needs `>=` for same-precedence left-associative operators. Fix the pratt parser to handle associativity properly, then remove the hack.

### 7. No validation that top-level functions have type annotations
**File:** `ModuleScopedTypeResolver.java:84`
```java
// TODO Need to validate the the function signature has type annotations
```
**Impact:** If a top-level function omits type annotations, inference proceeds but may produce confusing errors or wrong results later.
**Fix:** Add validation in `ModuleScopedTypeResolver` that all parameters and return type of module-level functions have explicit type annotations. Produce a clear error: "Top-level functions require type annotations."
**Test:** Write test that omits a param type on a top-level function, assert error message.

### 8. `resolveStruct` ModuleStruct branch — maybe unreachable
**File:** `MemberScopedTypeResolver.java:404`
```java
// TODO I don't think this branch should ever be called, maybe throw here instead?
case ModuleStruct s -> {
```
**Impact:** If reachable, the code works but may be subtly wrong (it resolves a module struct as an expression, which shouldn't happen). If unreachable, it's dead code.
**Fix:** Replace with `throw new IllegalStateException("ModuleStruct should not appear as expression")`. Run tests. If nothing fails, it's confirmed dead — leave the throw as a guard.

## Priority order

| # | Item | Risk if unfixed | Effort |
|---|------|----------------|--------|
| 1 | Iterator.zip type collision | Wrong runtime types | High — core type inference bug |
| 2 | Wrong funcType at line 725 | Silent wrong codegen | Medium — need to understand what's correct |
| 3 | Foreign field access broken | Feature gap | Low-Medium — likely small codegen fix |
| 7 | Missing top-level annotation check | Confusing errors | Low — validation + error message |
| 8 | ModuleStruct branch guard | Dead code | Trivial — replace with throw |
| 5 | TypeNodeNameResolver dead branch | Crash or dead code | Trivial — test + delete or fix |
| 6 | Pipe precedence hack | Fragile parser | Low — pratt parser tweak |
| 4 | Labeled args in parser | Feature gap | Medium — parser work |
