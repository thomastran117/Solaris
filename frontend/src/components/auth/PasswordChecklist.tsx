import { Check, X } from "lucide-react";
import { cn } from "../../lib/cn";
import { PASSWORD_RULES } from "../../schemas/auth";

/**
 * Live checklist of the backend's password rules (`@StrongPassword`). Point the
 * password input's `aria-describedby` at `id` so screen readers announce it.
 */
export function PasswordChecklist({
  password,
  id = "password-rules",
}: {
  password: string;
  id?: string;
}) {
  return (
    <ul id={id} className="grid gap-1 text-xs sm:grid-cols-2">
      {PASSWORD_RULES.map((rule) => {
        const met = rule.test(password);
        return (
          <li
            key={rule.id}
            className={cn(
              "flex items-center gap-1.5",
              met ? "text-success" : "text-muted-foreground"
            )}
          >
            {met ? (
              <Check className="size-3.5" aria-hidden />
            ) : (
              <X className="size-3.5" aria-hidden />
            )}
            {rule.label}
            <span className="sr-only">{met ? "(met)" : "(not met)"}</span>
          </li>
        );
      })}
    </ul>
  );
}
