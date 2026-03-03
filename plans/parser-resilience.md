# Parser Resilience Improvement Plan

## Design Decisions (from discussion)

1. **Trailing commas**: Universally allowed everywhere
2. **Error limit**: Cap at 10 displayed errors, show "... and X more errors" for the rest
3. **Newline auto-recovery**: When a newline separates struct members and no comma is present, auto-recover (continue parsing) but still report the missing comma as an error
4. **Keep machine-readable location prefix**: The `file:line:col` prefix in `Compiler.printErrors` is useful for tools and LLMs alongside the visual highlight

## Implementation

### Step 1: Write `ParserResilienceTest.java`

**File**: `src/test/java/com/pentlander/sasquach/rdparser/ParserResilienceTest.java`

Test infrastructure:
- `parseWithErrors(String source)` → calls `SasquachParser` and returns errors list without throwing
- `assertParseErrors(String source, int expectedErrorCount, String... messageSubstrings)` — helper that checks error count and that each error message contains the given substring
- `assertParsesOk(String source)` — helper that asserts no errors

#### Test cases (16 tests, grouped by category)

**Missing delimiters:**
1. `missingCommaBetweenStructMembers` — `Test { foo = 1\n bar = 2 }` → 1 error mentioning `,`, recovers and parses both members
2. `missingCommaBetweenStructMembers_sameLine` — `Test { foo = 1 bar = 2 }` (same line) → same error
3. `missingClosingParen` — `Test { foo = bar(1, 2 }` → error about expected `)`
4. `missingClosingCurly` — `Test { foo = 1, bar = 2` → error about expected `}`
5. `missingClosingBracket` — `Test { f = fn[A(x: A) -> x }` → error about `]`

**Extra/wrong delimiters:**
6. `extraClosingParen` — `Test { foo = bar()) }` → error about unexpected `)`
7. `doubleComma` — `Test { foo = 1,, bar = 2 }` → error on second comma
8. `wrongDelimiterForModule` — `Test ( foo = 1 )` → error saying expected `{`

**Missing tokens:**
9. `missingEqualsInMember` — `Test { foo 1 }` → error about expected `=`
10. `missingArrowInFunction` — `Test { f = fn(x) x }` → error about expected `->`
11. `missingExpressionAfterEquals` — `Test { foo = }` → error about expected expression

**Naming errors:**
12. `lowercaseModuleName` — `test { foo = 1 }` → error about module name needing uppercase

**Trailing commas (should succeed):**
13. `trailingCommaInStruct` — `Test { foo = 1, bar = 2, }` → no errors
14. `trailingCommaInFunctionArgs` — `Test { foo = bar(1, 2,) }` → no errors
15. `trailingCommaInTypeParams` — `Test { f = fn[A,](x: A) -> x }` → no errors

**Multiple errors:**
16. `multipleErrors` — `Test { foo = 1\n bar = baz(\n }` → reports both missing comma and unclosed paren (at least 2 errors)

### Step 2: Clean up error messages in `Parser.java`

**File**: `src/main/java/com/pentlander/sasquach/rdparser/Parser.java`

#### 2a: Remove `System.err.println` calls

Remove the `System.err.println` from `expect()` (line ~129) and `advanceWithError()` (line ~146).

#### 2b: Improve `addError()` message format

Current:
```java
private void addError(String expected) {
    var tokenFound = peekToken();
    var msg = "expected '%s', but found: %s".formatted(expected, tokenFound);
    errors.add(new ParseError(msg, tokenFound.range()));
}
```
The `tokenFound` calls `Token.toString()` which includes range info (`'bar' @ 3:5-3:8`).

Change to:
```java
private void addError(String expected) {
    var tokenFound = peekToken();
    var foundDesc = tokenFound.type() == TokenType.EOF
        ? "end of file"
        : "'" + tokenFound.lexeme() + "'";
    var msg = "expected %s, but found %s".formatted(expected, foundDesc);
    errors.add(new ParseError(msg, tokenFound.range()));
}
```

#### 2c: Deduplicate `expect()` error format

Current `expect()`:
```java
void expect(TokenType tokenType) {
    if (eat(tokenType)) return;
    var tokenFound = current < tokens.size() ? tokens.get(current) : null;
    var msg = "expected '%s', but found: %s".formatted(tokenType, tokenFound);
    addError(tokenType.toString());
    System.err.println(msg);
}
```

The local `msg` variable is redundant with what `addError` produces. Simplify to:
```java
void expect(TokenType tokenType) {
    if (eat(tokenType)) return;
    addError(tokenType.toString());
}
```

### Step 3: Error infrastructure improvements

#### 3a: Add error code enum to `ParseError`

**File**: `src/main/java/com/pentlander/sasquach/rdparser/Parser.java`

Add a `Kind` enum to `ParseError` so errors are programmatically identifiable:

```java
static class ParseError extends AbstractRangedError {
    enum Kind {
        EXPECTED_TOKEN,     // expected ',' but found 'foo'
        UNEXPECTED_TOKEN,   // unexpected token in this position
        UNCLOSED_DELIMITER, // unclosed '(' / '{' / '['
    }

    private final Kind kind;
    private final @Nullable String hint;

    ParseError(Kind kind, String message, @Nullable String hint, Range range) {
        super(message, range, null);
        this.kind = kind;
        this.hint = hint;
    }

    // Convenience for the common case (no hint)
    ParseError(Kind kind, String message, Range range) {
        this(kind, message, null, range);
    }

    Kind kind() { return kind; }
    @Nullable String hint() { return hint; }

    @Override
    public String toPrettyString(Source source) {
        var sb = new StringBuilder();
        sb.append(getMessage()).append('\n');
        sb.append(source.highlight(range));
        if (hint != null) {
            sb.append('\n').append("hint: ").append(hint);
        }
        return sb.toString();
    }
}
```

#### 3b: Update `addError` to use Kind and support hints

```java
void addError(String expected) {
    addError(ParseError.Kind.EXPECTED_TOKEN, expected, null);
}

void addError(ParseError.Kind kind, String expected, @Nullable String hint) {
    var tokenFound = peekToken();
    var foundDesc = tokenFound.type() == TokenType.EOF
        ? "end of file"
        : "'" + tokenFound.lexeme() + "'";
    var msg = "expected %s, but found %s".formatted(expected, foundDesc);
    errors.add(new ParseError(kind, msg, hint, tokenFound.range()));
}
```

#### 3c: Add error phase label to `Compiler.printErrors()`

**File**: `src/main/java/com/pentlander/sasquach/Compiler.java`

Currently `printErrors` prints `error:` for everything. Add phase awareness:

```java
static void printErrors(String phase, Sources sources, List<? extends Error> errors) {
    // ...
    var message = "%s:\n%s error: %s\n".formatted(rangedError.range(), phase, ...);
}
```

Call sites pass the phase: `printErrors("parse", ...)`, `printErrors("type", ...)`, etc.

Alternatively, add a `phase()` method to the `Error` interface returning a string, so each error type self-identifies. This is simpler since errors are already typed:

**File**: `src/main/java/com/pentlander/sasquach/Error.java`

```java
public sealed interface Error permits RangedError {
    String toPrettyString(Sources source);

    /** Compiler phase that produced this error (e.g. "parse", "name", "type"). */
    default String phase() { return ""; }
}
```

Override in concrete types:
- `ParseError` → `"parse"`
- `NameNotFoundError`, `DuplicateNameError` → `"name"`
- `TypeUnificationError`, `TypeMismatchError`, etc. → `"type"`
- `BasicError` → keep default `""`

Then `printErrors` uses it:
```java
var phaseStr = compileError.phase().isEmpty() ? "" : "[%s] ".formatted(compileError.phase());
var message = "%s:\n%serror: %s\n".formatted(range, phaseStr, prettyStr);
```

#### 3d: Make `addError` package-private in `Parser.java`

Change `private void addError(String expected)` to `void addError(String expected)` so `SasquachParser` can call it for recovery scenarios.

### Step 4: Struct member recovery in `SasquachParser.java`

**File**: `src/main/java/com/pentlander/sasquach/rdparser/SasquachParser.java`

#### 4a: Add `isStructStatementStart()` predicate

```java
private boolean isStructStatementStart() {
    return switch (p.peek()) {
        case USE, TYPE, TYPEALIAS, VALUE_NAME, DOT_DOT -> true;
        default -> false;
    };
}
```

#### 4b: Rewrite `struct(MarkOpened mark)` with recovery

Current:
```java
private MarkClosed struct(MarkOpened mark) {
    do {
        structStatement();
        if (!p.at(R_CURLY)) {
            p.expect(COMMA);
        }
    } while (!p.at(R_CURLY) && !p.isAtEnd());
    p.expect(R_CURLY);
    return p.close(mark, TreeKind.EXPR_STRUCT);
}
```

New:
```java
private MarkClosed struct(MarkOpened mark) {
    while (!p.at(R_CURLY) && !p.isAtEnd()) {
        if (isStructStatementStart()) {
            structStatement();
            if (!p.at(R_CURLY)) {
                if (!p.eat(COMMA)) {
                    // Auto-recover on newline: next token starts a valid statement or closes struct
                    if (isStructStatementStart() || p.at(R_CURLY)) {
                        p.addError(ParseError.Kind.EXPECTED_TOKEN, "','",
                            "add ',' between struct members");
                    } else {
                        // Skip unexpected tokens until we can recover
                        p.addError(ParseError.Kind.EXPECTED_TOKEN, "',' or '}'", null);
                        while (!p.at(R_CURLY) && !p.at(COMMA) && !isStructStatementStart() && !p.isAtEnd()) {
                            p.advance();
                        }
                        p.eat(COMMA); // consume recovery comma if found
                    }
                }
            }
        } else {
            // Can't start a statement here — skip the token
            p.advanceWithError("struct member (use, type, value name, or '..')");
        }
    }
    p.expect(R_CURLY);
    return p.close(mark, TreeKind.EXPR_STRUCT);
}
```

### Step 5: Expression delimiter recovery

**File**: `src/main/java/com/pentlander/sasquach/rdparser/SasquachParser.java`

#### 5a: Fix `L_PAREN` case in `exprDelimited()` (missing close paren error message)

Current silent `ERROR_TREE`:
```java
case L_PAREN -> {
    p.advance();
    // ...
    } else {
        yield p.close(mark, TreeKind.ERROR_TREE);
    }
}
```

Change to:
```java
} else {
    p.addError(ParseError.Kind.UNCLOSED_DELIMITER, "')'",
        "add ')' to close the parenthesized expression");
    yield p.close(mark, TreeKind.EXPR_PAREN);
}
```

#### 5b: Fix UNARY fallthrough in `exprState` (better error message)

Current:
```java
} else {
    p.advanceWithError("invalid expr");
    shouldContinue = false;
}
```

Change to:
```java
} else {
    p.advanceWithError("expression");
    shouldContinue = false;
}
```

This produces: `"expected expression, but found ')'"` — much clearer.

### Step 6: Guard `assertAt` crash sites

**File**: `src/main/java/com/pentlander/sasquach/rdparser/SasquachParser.java`

#### 6a: `funcExpr()` — remove `assertAt(L_PAREN)`, make `functionParamList` safe

Current:
```java
private void funcExpr() {
    p.expect(FN);
    if (p.at(L_BRACK)) { typeParamList(); }
    assertAt(L_PAREN);       // <-- CRASHES if user writes `fn -> x`
    functionParamList();
    // ...
}
```

Change `functionParamList` to handle the missing `(` gracefully:

```java
private void functionParamList() {
    if (!p.at(L_PAREN)) {
        p.addError(ParseError.Kind.EXPECTED_TOKEN, "'('",
            "function parameter list must start with '('");
        var mark = p.open();
        p.close(mark, TreeKind.FUNCTION_PARAM_LIST);
        return;
    }
    assertTree(L_PAREN, TreeKind.FUNCTION_PARAM_LIST,
        () -> commaSeparated(R_PAREN, () -> p.at(VALUE_NAME), this::functionParam));
}
```

And in `funcExpr()`, remove the `assertAt(L_PAREN)`:
```java
private void funcExpr() {
    p.expect(FN);
    if (p.at(L_BRACK)) { typeParamList(); }
    functionParamList();   // handles missing '(' gracefully now
    // ...
}
```

#### 6b: `qualifiedName()` — guard the `assertAt`

Current:
```java
private void qualifiedName() {
    assertAt(TYPE_NAME, VALUE_NAME);
```

Called from `structStatement()` in the `USE` case. User writes `use ,` → crash.

```java
private void qualifiedName() {
    if (!p.at(TYPE_NAME) && !p.at(VALUE_NAME)) {
        p.addError("qualified name (e.g. 'std/Option')");
        var mark = p.open();
        p.close(mark, TreeKind.QUALIFIED_NAME);
        return;
    }
    var mark = p.open();
    p.advance();
    // ... rest unchanged
}
```

#### 6c: `structStatement()` default case — improve error message

Current:
```java
default -> {
    if (!p.isAtEnd()) {
        p.advanceWithError("unexpected token '%s'".formatted(p.peekToken()));
    }
}
```

Change to:
```java
default -> {
    if (!p.isAtEnd()) {
        p.advanceWithError("struct member");
    }
}
```

This produces: `"expected struct member, but found ','"` — clear and consistent with the `addError` format.

### Step 7: Trailing comma support

Trailing commas already work in `commaSeparated` — after eating a comma, the `while (!p.at(endToken))` check exits naturally. ✓

The new `struct()` from step 4b handles trailing commas naturally because the while condition checks `!p.at(R_CURLY)` first. ✓

Just verify with tests (step 1, cases 13-15).

### Step 8: Display error truncation

**File**: `src/main/java/com/pentlander/sasquach/CompilationException.java`

```java
private static final int MAX_DISPLAYED_ERRORS = 10;

private static String errorMessage(Sources sources, List<? extends Error> errors) {
    StringBuilder stringBuilder = new StringBuilder();
    int displayed = Math.min(errors.size(), MAX_DISPLAYED_ERRORS);
    for (int i = 0; i < displayed; i++) {
        stringBuilder.append("error: %s\n".formatted(errors.get(i).toPrettyString(sources)));
    }
    int remaining = errors.size() - displayed;
    if (remaining > 0) {
        stringBuilder.append("... and %d more error%s\n".formatted(remaining, remaining == 1 ? "" : "s"));
    }
    return stringBuilder.toString();
}
```

**File**: `src/main/java/com/pentlander/sasquach/Compiler.java` — update `printErrors()` similarly:

```java
static void printErrors(Sources sources, List<? extends Error> errors) {
    if (errors.isEmpty()) return;
    int displayed = Math.min(errors.size(), 10);
    for (int i = 0; i < displayed; i++) {
        Error compileError = errors.get(i);
        var message = switch (compileError) {
            case BasicError basicError -> "error: %s\n".formatted(basicError.toPrettyString(sources));
            case RangedError rangedError ->
                "%s:\nerror: %s\n".formatted(rangedError.range(),
                    rangedError.toPrettyString(sources));
        };
        System.out.print(message);
    }
    int remaining = errors.size() - displayed;
    if (remaining > 0) {
        System.out.printf("... and %d more error%s%n", remaining, remaining == 1 ? "" : "s");
    }
}
```

## Files to modify (summary)

| File | Type | Changes |
|------|------|---------|
| `src/test/java/.../rdparser/ParserResilienceTest.java` | **NEW** | 16 test cases for parser error recovery |
| `src/main/java/.../rdparser/Parser.java` | Edit | `ParseError` gets `Kind` enum + `hint` field, clean error messages, remove stderr, make `addError` package-private |
| `src/main/java/.../rdparser/SasquachParser.java` | Edit | Struct recovery, expression recovery, guard assertAt sites, add `isStructStatementStart`, use `Kind`/hints in `addError` calls |
| `src/main/java/.../Error.java` | Edit | Add `phase()` default method |
| `src/main/java/.../CompilationException.java` | Edit | Error display truncation (10 max) |
| `src/main/java/.../Compiler.java` | Edit | Error display truncation + phase label in `printErrors()` |

## Implementation order

1. Steps 2a-c: Clean up error messages, simplify `expect()` (small, safe)
2. Step 3a-b: Add `Kind`/`hint` to `ParseError`, update `addError` overloads
3. Step 3c: Add `phase()` to `Error` interface, override in concrete types
4. Step 3d: Make `addError` package-private
5. Step 4: Struct recovery (`isStructStatementStart`, rewrite `struct()`)
6. Step 5: Expression delimiter recovery
7. Step 6: Guard crash sites
8. Step 7: Verify trailing commas
9. Step 8: Display error truncation
10. Step 1: Write all tests (some written incrementally as recovery improves)

In practice, I'll write a few tests first to establish baseline behavior, then implement fixes, then add/update tests to assert the improved behavior.
