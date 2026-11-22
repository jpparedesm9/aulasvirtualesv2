# Code comment convention (Natural Docs, in English)

Official guide: <https://www.naturaldocs.org/reference/>. This page is the minimum needed to write consistent comments in Java and TypeScript.

## Standing rule: comments are written in English

**Every comment in code — new or edited — is written in English**, always. This applies to Javadoc/TSDoc, inline comments, test comments and config comments. Existing comments in Spanish are translated when the file is touched. User-facing text (UI messages, error messages, translations, docs for end users, the Obsidian memory) keeps its own language; only *code comments* are English.

Keep untranslated, because they are data and not comments: string literals, i18n keys, identifiers, domain terms that name a product concept (for example «Acceso de plataforma» as a UI label) and verbatim quotes of external error messages.

## Golden rule

A comment is a Natural Docs comment when its **first line is `Keyword: Title`**. It sits directly above the element it documents and never shares a line with code. Explain the **why** (contract, invariants, decisions, side effects), not what the code already says.

## Keywords we use

| Keyword | Used for |
|---|---|
| `File:` | A TS file with several pieces (utilities, `proxy.ts`) |
| `Class:` / `Interface:` / `Enum:` / `Type:` | Classes, records, interfaces, enums and types |
| `Function:` | Methods, functions, hooks, components |
| `Constant:` / `Variable:` | Exported constants and variables that carry meaning |
| `Constants:` + list | A group of related constants |
| `Group:` | Groups members inside a long file |

## Sections inside the text

- Headings: a line with an initial capital ending in `:` after a blank line (`Parameters:`, `Returns:`, `Throws:`, `About:`, `See Also:`).
- Parameters: a definition list `name - description` under `Parameters:`.
- Lists with `-`. Bold `*text*`. A new paragraph is separated by a blank line.
- Example code: a `--- Code` line (or `--- Java`, `--- TypeScript`), closed by a `---` line.

## Java

- `/** ... */` block. **Do not** use Javadoc tags (`@param`, `@return`, `@throws`): with them the comment is read as Javadoc, not as Natural Docs. `Parameters:`, `Returns:` and `Throws:` take their place.
- Inline, keep `{@link X}` and `{@code x}` (they read well in the IDE). Do not write `<Name>` in Java: Javadoc treats it as HTML.

```java
/**
 * Class: TenantContext
 *
 * Active institution of the current thread (ThreadLocal) ...
 */
public final class TenantContext {

    /**
     * Function: runAs
     *
     * Runs the action under another institution and restores the previous one afterwards.
     *
     * Parameters:
     *
     *    tenantId - Institution the action runs under; null clears the context.
     *    action   - Work to run.
     *
     * Returns:
     *
     *    Whatever the action returns.
     */
    public static <T> T runAs(UUID tenantId, Supplier<T> action) { ... }
}
```

## TypeScript / TSX

- `/** ... */` block with `Keyword: Title` on the first line. `<Name>` links work.
- Files with several functions: `File:` at the top.

```ts
/**
 * Function: safeNext
 *
 * Validates the `next` parameter of a sign-in so it cannot become an open redirect.
 *
 * Parameters:
 *
 *    raw - Raw value from the URL.
 *
 * Returns:
 *
 *    A safe internal path, or `/`.
 */
```

## What to document first

1. **Contracts between modules**: the public API of each module (root package, not `internal`).
2. **Security and multi-institution**: institution context, permissions, CSP, CSRF, session.
3. **Money**: PagoPlux, PayPal, billing, settlement.
4. **Services with business rules** that the signature does not reveal.

Do not comment getters, trivial records or code that explains itself.

## Rules when commenting

- Comments only: never change behaviour, names or formatting in a commenting pass.
- Do not invent: everything stated is checked against the code. If something is unclear, leave it out.
- Keep the useful content of existing comments (spec references, dates, findings); restructure it, do not delete it.
- A stale comment is worse than none: when the code changes, the comment changes with it.
