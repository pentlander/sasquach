# Todo List

## Grammar Simplification (LL(1))
Make the grammar LL(1) by eliminating all backtracking and multi-token lookahead from the parser.
Each change builds on the prior.

1. **Split `NAME` into `TYPE_NAME` / `VALUE_NAME` in Scanner** — Emit `TYPE_NAME` for uppercase-initial identifiers, `VALUE_NAME` for lowercase/underscore-initial. Makes named struct vs var reference LL(1).
2. **Make `recur` a keyword** — Add `recur` to scanner keywords, parse as `EXPR_RECUR`. Removes string-comparison hack in AstBuilder.
3. **Introduce `fn` keyword for lambdas and function types** — `(x) -> x + 1` becomes `fn(x) -> x + 1`. `(x: Int) -> Int` becomes `fn(x: Int) -> Int`. Eliminates paren/tuple/lambda backtracking and type-level multi-token lookahead.
4. ~~**Introduce `struct` keyword for anonymous struct literals** — `{ foo = bar }` becomes `struct { foo = bar }`. `{` alone is always a block. Eliminates block/struct backtracking.~~
* Unify FunctionCall and ForeignFunctionCall
* Symbol table for names
* Preconditions built into type signature
* Implement default parameters

## Right Now
* Add sugar for importing multiple modules from the same package, e.g. `use std/{Eq, Result, Option},`
* Add a list of import preludes for commonly used std modules, e.g. `Option`, `Result`, etc.
* Expand imports of `std/**` to `sasquach/std/**` at compile time and change the base directory that the stdlib files come from. All the files *should* be namespaced by sasquach, but requiring users to type it out every time would be a PITA
* Figure out how to automatically derive a small set of functions for a struct at compile time
  * Keep the set small to make it simpler
  * toString, serialize/deserialize, hash, equals, compare
  * Maybe not that simple since the struct object itself needs to implement them
* Need some way to express `equals` and `hashCode` on structs for Java interop
* Infer struct types in lambdas before the concrete struct type is found. If an empty TypeVariable is found where a struct is expected, infer the inner type as a struct with an unnamed row variable
* Only create `TypeVariable`s via a factory that keeps track of all the variables that get created. At the end of a named function, throw if any of the variables are unresolved
* Separate TypeNode into UnresolvedTypeNode and TypeNode where the former does not have a `type` method. `NamedTypeResolver` handles the conversion and is able to do things like create type variables for missing parameters and generate struct names
* Implement tuple destructuring
* Implement `else` in match
* Implement void expression `()`

## Co-recursive type expansion
`StructTypeNode.type()` eagerly expands named type references, which causes a stack overflow on co-recursive types. This blocks the serde design: `Serializer.StructSerializer` needs to reference `Serialize.T[T]` in its `field` method signature (to accept a value + its serializer), but `Serialize.T[A]` references `Serializer.T[E]`, creating a cycle `Serializer ↔ Serialize`. The current workaround is a thunk-based `field: fn(name, serializeField: fn() -> Result)` which breaks the cycle but adds boilerplate for manual implementations.

The fix is equi-recursive type handling (standard for structural type systems — OCaml, TypeScript): stop eagerly expanding at named type boundaries, produce a lazy `ResolvedNamedType` wrapper instead, and add a visited set during type unification to short-circuit on re-encountered type pairs. This would let `field` have the cleaner signature `fn[T](name: String, value: T, ser: Serialize.T[T]) -> Result.T[(), E]`.
