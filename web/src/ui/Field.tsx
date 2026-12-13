import { Children, cloneElement, type CSSProperties, isValidElement, type ReactElement, type ReactNode, useId } from "react";

/**
 * P1 label association (a11yweb-01). Wraps a SINGLE labelable control, injecting a
 * useId-stable id and pointing the visible `<label htmlFor>` at it — so a screen reader
 * speaks the label on focus instead of "edit box, blank". `label` CSS is already
 * `display:block` (styles.css), so this reproduces the existing `.field` block verbatim
 * plus the association.
 *
 * `label` is ReactNode so a nested badge / copy-flash can ride inside it; `hint` renders
 * advisory text (strength bar, "passwords don't match", muted notes) AFTER the control,
 * inside the same `.field` so spacing is preserved.
 *
 * BL-2: apply ONLY to blocks whose single child is itself a labelable element
 * (`input` / `select` / `textarea`). For `.secret-row` wrappers, `PasswordField` (which
 * never forwards `id` to its inner input), and multi-control blocks, put an `aria-label`
 * on the actual inner `<input>` instead — `cloneElement` here would land the id on a
 * wrapper `<div>` and associate the label with nothing. The one wrapper it does see through is a
 * `.secret-row` whose first child is the field (a field drawn with its Show press beside it): the id
 * goes on that field, so the label points at it and a click on the label focuses it.
 */
export function Field({
  label,
  children,
  hint,
  style,
  prompt,
}: {
  label: ReactNode;
  children: ReactElement;
  hint?: ReactNode;
  /** Preserves the inline `.field` styling some rows rely on (e.g. `flex: 1`). */
  style?: CSSProperties;
  /** H49: the label is a SENTENCE-length prompt ("Type the FIRST 16 characters of…"), not a
   *  caption — rendered in normal case (`label.prompt`, styles.css) so its length and its
   *  emphasis capitals survive; the association is unchanged. */
  prompt?: boolean;
}) {
  const id = useId();
  return (
    <div className="field" style={style}>
      <label htmlFor={id} className={prompt ? "prompt" : undefined}>{label}</label>
      {withId(children, id)}
      {hint}
    </div>
  );
}

/** [child] with [id] on the control the label names: the child itself, or the field a `.secret-row` begins with. */
function withId(child: ReactElement, id: string): ReactElement {
  const props = child.props as { className?: unknown; children?: ReactNode };
  if (child.type !== "div" || props.className !== "secret-row") return cloneElement(child, { id });
  const [field, ...rest] = Children.toArray(props.children);
  if (!isValidElement(field)) return cloneElement(child, { id });
  return cloneElement(child, {}, cloneElement(field as ReactElement<{ id?: string }>, { id }), ...rest);
}
