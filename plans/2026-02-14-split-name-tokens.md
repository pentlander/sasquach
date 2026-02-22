# Plan: Split `NAME` into `TYPE_NAME` / `VALUE_NAME`

Grammar simplification step 1. Replace the single `NAME` token with `TYPE_NAME`
(uppercase-initial identifiers) and `VALUE_NAME` (lowercase/underscore-initial).
This eliminates the `tryParse` backtracking for named struct vs variable reference
in `exprState()`.

## Design Decisions

### Token classification rule
- `TYPE_NAME`: first character is uppercase (`Character.isUpperCase`)
- `VALUE_NAME`: everything else (lowercase, underscore — `_0`, `_1`, etc.)
- Keywords are unchanged — they match before the upper/lower check

### Named struct detection replaces backtracking
The current `tryParse` in `exprState() UNARY` is replaced with bounded lookahead
via `isNamedStructStart()`:

```
TYPE_NAME L_CURLY                         → named struct
TYPE_NAME L_BRACK ... R_BRACK L_CURLY     → named struct with type args
TYPE_NAME DOT TYPE_NAME L_CURLY           → qualified named struct
TYPE_NAME DOT TYPE_NAME L_BRACK ... L_CURLY → qualified named struct with type args
TYPE_NAME (anything else)                 → var ref (pratt handles DOT, apply, etc.)
```

This is deterministic bounded lookahead, not backtracking. No exceptions, no state
restoration.

### Constructor/function references work naturally
`Option.Some` as a value reference (e.g., `map(Option.Some)`) parses as
`EXPR_MEMBER_ACCESS(EXPR_VAR_REF(Option), EXPR_VAR_REF(Some))` — the TYPE_NAME
doesn't see L_CURLY, so it emits a var ref and the pratt parser handles DOT as
member access. The type system resolves whether it's a constructor function, a
module member, etc.

### Error message quality
`TokenType.toString()` should produce user-friendly names:
- `TYPE_NAME` → `"uppercase name"` 
- `VALUE_NAME` → `"name"`

Convention violations (lowercase type name, uppercase variable) become early parse
errors with clear messages rather than confusing downstream failures.

### Qualified names accept either token
`use std/Option` has lowercase `std` and uppercase `Option`. The `qualifiedName()`
parser method uses helpers that accept either token type.

## Files Modified

1. `Scanner.java`
2. `Parser.java`
3. `SasquachParser.java`
4. `AstBuilder.java`

No `.sasq` source files or test source strings need changing.

## Step 1: Scanner.java

### TokenType enum
Replace `NAME` with `TYPE_NAME` and `VALUE_NAME`.

```java
// Before
NAME, CHAR, STRING, INT_LIKE, DOUBLE_LIKE,

// After
TYPE_NAME, VALUE_NAME, CHAR, STRING, INT_LIKE, DOUBLE_LIKE,
```

### TokenType.toString()

```java
// Before
case NAME -> "Name";

// After
case TYPE_NAME -> "uppercase name";
case VALUE_NAME -> "name";
```

### addIdentifier()

```java
// Before
var tokenType = KEYWORDS.getOrDefault(text, NAME);
addToken(tokenType);

// After
var tokenType = KEYWORDS.getOrDefault(text, 
    Character.isUpperCase(text.charAt(0)) ? TYPE_NAME : VALUE_NAME);
addToken(tokenType);
```

## Step 2: Parser.java

Add helper methods for positions that accept either token type:

```java
boolean atName() {
    return at(TYPE_NAME) || at(VALUE_NAME);
}

boolean eatName() {
    return eat(TYPE_NAME) || eat(VALUE_NAME);
}

void expectName() {
    if (!eatName()) {
        // Triggers error reporting
        expect(VALUE_NAME);
    }
}
```

## Step 3: SasquachParser.java

### 3a. Deterministic TYPE_NAME sites (11)

| Method | Code | Token |
|--------|------|-------|
| `compilationUnit()` | `p.at(NAME)` | `p.at(TYPE_NAME)` |
| `module()` | `expectOpen(NAME)` | `expectOpen(TYPE_NAME)` |
| `typeParamList()` | `p.eat(NAME)` | `p.eat(TYPE_NAME)` |
| `sumTypeDef()` | `p.expect(NAME)` | `p.expect(TYPE_NAME)` |
| `namedType()` first | `expectOpen(NAME)` | `expectOpen(TYPE_NAME)` |
| `namedType()` after DOT | `p.expect(NAME)` | `p.expect(TYPE_NAME)` |
| `isTypeExprStart()` | `case NAME` | `case TYPE_NAME` |
| `typeExpr()` | `case NAME -> namedType()` | `case TYPE_NAME -> namedType()` |
| `structStatement()` TYPE | `p.expect(NAME)` | `p.expect(TYPE_NAME)` |
| `isPatternStart()` | `p.peek() == NAME` | `p.peek() == TYPE_NAME` |
| `structType()` spread | `p.at(NAME) namedType()` | `p.at(TYPE_NAME) namedType()` |

### 3b. Deterministic VALUE_NAME sites (7)

| Method | Code | Token |
|--------|------|-------|
| `structType()` member | `case NAME` | `case VALUE_NAME` |
| `varDecl()` | `p.expect(NAME)` | `p.expect(VALUE_NAME)` |
| `functionParam()` assert | `assertTree(NAME, ...)` | `assertTree(VALUE_NAME, ...)` |
| `functionParam()` eat | `p.eat(NAME)` | `p.eat(VALUE_NAME)` |
| `functionParamList()` | `p.at(NAME)` | `p.at(VALUE_NAME)` |
| `structStatement()` member | `case NAME` | `case VALUE_NAME` |
| `exprState()` after POUND | `p.expect(NAME)` | `p.expect(VALUE_NAME)` |

### 3c. Accept either (3)

| Method | Code | Change |
|--------|------|--------|
| `qualifiedName()` assert | `assertTree(NAME, ...)` | Use `p.atName()`, `p.advance()` |
| `qualifiedName()` expect | `p.expect(NAME)` | `p.expectName()` |
| `pattern()` bindings | `p.at(NAME)` | `p.at(VALUE_NAME)` (bindings are always lowercase, but `_` wildcard too) |

### 3d. typeExpr() L_PAREN lookahead (1)

Update the `nth(1)` check:
```java
// Before
case NAME -> { ... }

// After  
case TYPE_NAME, VALUE_NAME -> { ... }
```

(This entire block goes away in Change 3 with the `fn` keyword.)

### 3e. atExprStart() (1)

```java
// Before
return p.at(NAME) || atExprDelimitedStart();

// After
return p.at(TYPE_NAME) || p.at(VALUE_NAME) || atExprDelimitedStart();
```

### 3f. exprState() UNARY — the key change (1)

Replace the backtracking block with deterministic dispatch:

```java
// Before
} else if (p.at(NAME)) {
    var mark = p.open();
    boolean parsedNamedStruct = tryParse(() -> {
        namedType();
        if (p.startOfLine()) {
            throw new BacktrackException("'{' must be on the same line as struct name");
        }
        struct();
    });
    if (parsedNamedStruct) {
        p.close(mark, TreeKind.EXPR_NAMED_STRUCT);
    } else {
        p.advance();
        if (p.eat(POUND)) {
            p.expect(NAME);
            p.close(mark, TreeKind.EXPR_FOREIGN_ACCESS);
        } else {
            p.close(mark, TreeKind.EXPR_VAR_REF);
        }
    }
    ...
}

// After
} else if (p.at(TYPE_NAME)) {
    var mark = p.open();
    if (p.nth(1) == POUND) {
        // Foreign access: System#out
        p.advance();
        p.advance(); // POUND
        p.expect(VALUE_NAME);
        p.close(mark, TreeKind.EXPR_FOREIGN_ACCESS);
    } else if (isNamedStructStart()) {
        // Named struct: Foo { ... }, Foo.T { ... }, Foo[Int] { ... }
        namedType();
        struct();
        p.close(mark, TreeKind.EXPR_NAMED_STRUCT);
    } else {
        // Bare type reference: None, Option (let pratt handle DOT, APPLY)
        p.advance();
        p.close(mark, TreeKind.EXPR_VAR_REF);
    }
    opState.addOperand(mark);
    opState.toggleState();
} else if (p.at(VALUE_NAME)) {
    // Always a var reference
    var mark = p.open();
    p.advance();
    p.close(mark, TreeKind.EXPR_VAR_REF);
    opState.addOperand(mark);
    opState.toggleState();
}
```

### 3g. isNamedStructStart() — new helper

Bounded lookahead to detect named struct construction:

```java
private boolean isNamedStructStart() {
    // We're at TYPE_NAME. Check if this is followed by { (possibly after
    // DOT TYPE_NAME and/or type args in brackets).
    int offset = 1;
    
    // Skip optional DOT TYPE_NAME (qualified name)
    if (p.nth(offset) == DOT && p.nth(offset + 1) == TYPE_NAME) {
        offset += 2;
    }
    
    // Skip optional type args [...]
    if (p.nth(offset) == L_BRACK) {
        offset++;
        int depth = 1;
        while (depth > 0 && p.nth(offset) != EOF) {
            if (p.nth(offset) == L_BRACK) depth++;
            else if (p.nth(offset) == R_BRACK) depth--;
            offset++;
        }
    }
    
    // Must be followed by L_CURLY on the same line
    // Note: startOfLine check needs adjustment to work with offset
    return p.nth(offset) == L_CURLY;
}
```

Note: The `startOfLine` check for the L_CURLY needs thought. Currently `startOfLine()`
checks `current`. We may need a `startOfLineAt(offset)` or just check that offset is
small enough that we haven't crossed a newline. Alternatively, since the existing
`startOfLine` approach checks the token index against `newlineTokenIndexes`, we can
add `boolean isNewlineBefore(int lookahead)` to Parser.

## Step 4: AstBuilder.java

### TYPE_NAME (8 sites)

| Method | Current | Change |
|--------|---------|--------|
| `assertStruct()` type name | `expectToken(TokenType.NAME)` | `expectToken(TokenType.TYPE_NAME)` |
| `assertStruct()` variant name | `expectToken(TokenType.NAME)` | `expectToken(TokenType.TYPE_NAME)` |
| `assertNamedTypeNode()` first | `expectToken(TokenType.NAME)` | `expectToken(TokenType.TYPE_NAME)` |
| `assertNamedTypeNode()` second | `eatToken(TokenType.NAME)` | `eatToken(TokenType.TYPE_NAME)` |
| `eatTypeParams()` | `filterChildren(TokenType.NAME)` | `filterChildren(TokenType.TYPE_NAME)` |
| `expectTypeId()` | `expectToken(TokenType.NAME)` | `expectToken(TokenType.TYPE_NAME)` |
| `expectForeignTypeId()` | `expectToken(TokenType.NAME)` | `expectToken(TokenType.TYPE_NAME)` |

### VALUE_NAME (5 sites)

| Method | Current | Change |
|--------|---------|--------|
| `expectPattern()` tuple vars | `filterChildren(TokenType.NAME)` | `filterChildren(TokenType.VALUE_NAME)` |
| `expectPattern()` struct vars | `filterChildren(TokenType.NAME)` | `filterChildren(TokenType.VALUE_NAME)` |
| `assertStruct()` member dispatch | `case NAME` | `case VALUE_NAME` |
| `expectFunctionParameterList()` | `eatToken(TokenType.NAME)` | `eatToken(TokenType.VALUE_NAME)` |
| `expectName()` | `expectToken(TokenType.NAME)` | `expectToken(TokenType.VALUE_NAME)` |

### Accept either (3 sites)

| Method | Current | Change |
|--------|---------|--------|
| `expectId()` | `expectToken(TokenType.NAME)` | Accept either; add helper or check both |
| `qualifiedName` names | `filterChildren(TokenType.NAME)` | `filterChildren(TokenType.TYPE_NAME, TokenType.VALUE_NAME)` — note `filterChildren` already takes varargs of TreeKind; need to add/use a token varargs variant |
| `qualifiedName` segment filter | same | same approach |

For `expectId()`, the cleanest approach: keep it accepting either token by
checking both, since it's used for module ids (uppercase), field ids (lowercase),
and member ids (either).

```java
private static Id expectId(TreeReader tr) {
    // Accept either TYPE_NAME or VALUE_NAME
    var token = tr.peekToken();
    if (token.hasType(TokenType.TYPE_NAME) || token.hasType(TokenType.VALUE_NAME)) {
        tr.advance();
        return id(token);
    }
    // Fall through to error
    return id(tr.expectToken(TokenType.VALUE_NAME));
}
```

## Step 5: Verify

```bash
./gradlew test
```

All tests should pass without any `.sasq` or test string changes.

## Outcome

- `tryParse` backtracking for named struct vs var reference: **eliminated**
- Named struct construction: deterministic via `TYPE_NAME` + bounded lookahead for `L_CURLY`
- Constructor/function references (`Option.Some`, `map(Option.Some)`): work naturally
- Convention violations: caught early with clear error messages
- Remaining backtracking sites (2): paren/tuple/lambda (`L_PAREN`) and block/struct (`L_CURLY`) — addressed in Changes 3 and 4
