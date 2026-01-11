# Sasquach

Sasquach is a statically-typed, functional programming language that compiles to JVM bytecode. It provides structural typing, full type inference, generics, and Java interoperability.

## Tech Stack

- **Implementation**: Java 22+ with preview features
- **Build**: Gradle (Kotlin DSL)
- **Target**: JVM bytecode
- **Testing**: JUnit 5, AssertJ, Mockito

## Build & Test Commands

```bash
# Build the project
./gradlew build

# Run tests
./gradlew test

# Run a specific test class
./gradlew test --tests "com.pentlander.sasquach.e2e.BasicsE2ETest"

# Run the CLI
./gradlew run --args="build <source-path>"
./gradlew run --args="run <source-path>"
```

## Project Structure

```
src/main/java/com/pentlander/sasquach/
├── ast/           # Abstract Syntax Tree nodes
├── tast/          # Typed AST (after type resolution)
├── rdparser/      # Recursive Descent Parser (Scanner, Parser, AstBuilder)
├── nameres/       # Name Resolution phase
├── type/          # Type system & Type Resolver
├── backend/       # JVM Bytecode generation (uses ASM)
├── cli/           # CLI commands (Build, Run)
└── runtime/       # Runtime support classes (StructBase, bootstrap methods)

src/main/sasquach/sasquach/std/  # Standard library (.sasq source files)
src/test/java/                    # Tests (e2e/, rdparser/, nameres/)
```

## Compiler Pipeline

```
Source (.sasq) → Scanner → Parser → AstValidator → NameResolver → TypeResolver → BytecodeGenerator → .class files
```

## Code Conventions

- **Java records** for immutable data structures (uses record-builder for builders)
- **AST nodes** suffixed with type (e.g., `BinaryExpression`, `NamedFunction`)
- **Typed AST nodes** prefixed with `T` (e.g., `TModuleDeclaration`, `TNamedFunction`)
- **Error handling** via `RangedError` with source location tracking
- **Nullness** annotations from jspecify (`@NullUnmarked`)

## Key Architecture Notes

- Modules are the primary unit of compilation
- Top-level functions require type annotations; local functions use inference
- Structural typing implemented via row polymorphism
- Java interop uses `use foreign` imports
- `invokedynamic` used for structural typing and method dispatch

## Documentation

- `NOTES.md` - Technical design notes and language specification
- `DECISIONS.md` - Architecture decision log
- `TODO.md` - Development roadmap
