import { z } from "zod";

/** Mirrors backend `StrongPasswordValidator` (`@StrongPassword(minLength = 8)`). */
export const PASSWORD_RULES = [
  {
    id: "length",
    label: "At least 8 characters",
    test: (v: string) => v.length >= 8,
  },
  {
    id: "upper",
    label: "An uppercase letter",
    test: (v: string) => /[A-Z]/.test(v),
  },
  {
    id: "lower",
    label: "A lowercase letter",
    test: (v: string) => /[a-z]/.test(v),
  },
  { id: "digit", label: "A number", test: (v: string) => /\d/.test(v) },
  {
    id: "symbol",
    label: "A symbol (@ $ ! % * ? & . _ -)",
    test: (v: string) => /[@$!%*?&._-]/.test(v),
  },
] as const;

const email = z
  .string()
  .trim()
  .min(1, "Enter your email address")
  .email("Enter a valid email address");

export const loginSchema = z.object({
  email,
  // LoginRequest requires at least 8 characters.
  password: z
    .string()
    .min(1, "Enter your password")
    .min(8, "Passwords are at least 8 characters"),
});
export type LoginValues = z.infer<typeof loginSchema>;

export const signupSchema = z
  .object({
    email,
    password: z
      .string()
      .min(1, "Choose a password")
      .refine(
        (v) => PASSWORD_RULES.every((rule) => rule.test(v)),
        "Your password doesn't meet all the requirements"
      ),
    confirmPassword: z.string().min(1, "Confirm your password"),
    acceptTerms: z.literal(true, {
      error: "Accept the terms and privacy policy to continue",
    }),
  })
  .refine((v) => v.password === v.confirmPassword, {
    path: ["confirmPassword"],
    message: "Passwords don't match",
  });
export type SignupValues = z.infer<typeof signupSchema>;

const strongPassword = (empty: string) =>
  z
    .string()
    .min(1, empty)
    .refine(
      (v) => PASSWORD_RULES.every((rule) => rule.test(v)),
      "Your password doesn't meet all the requirements"
    );

export const emailOnlySchema = z.object({ email });
export type EmailOnlyValues = z.infer<typeof emailOnlySchema>;

export const resetPasswordSchema = z
  .object({
    password: strongPassword("Choose a new password"),
    confirmPassword: z.string().min(1, "Confirm your new password"),
  })
  .refine((v) => v.password === v.confirmPassword, {
    path: ["confirmPassword"],
    message: "Passwords don't match",
  });
export type ResetPasswordValues = z.infer<typeof resetPasswordSchema>;

export const changePasswordSchema = z
  .object({
    currentPassword: z.string().min(1, "Enter your current password"),
    newPassword: strongPassword("Choose a new password"),
    confirmPassword: z.string().min(1, "Confirm your new password"),
  })
  .refine((v) => v.newPassword === v.confirmPassword, {
    path: ["confirmPassword"],
    message: "Passwords don't match",
  })
  .refine((v) => v.newPassword !== v.currentPassword, {
    path: ["newPassword"],
    message: "Choose a password you haven't used here",
  });
export type ChangePasswordValues = z.infer<typeof changePasswordSchema>;

/** Mirrors backend `UpdateProfileRequest` limits. */
export const profileSchema = z.object({
  firstName: z.string().trim().max(100, "100 characters at most"),
  lastName: z.string().trim().max(100, "100 characters at most"),
  phoneNumber: z
    .string()
    .trim()
    .max(30, "30 characters at most")
    .refine(
      (v) => v === "" || /^\+?[0-9 ().-]{7,30}$/.test(v),
      "Enter a valid phone number"
    ),
  address: z.string().trim().max(255, "255 characters at most"),
});
export type ProfileValues = z.infer<typeof profileSchema>;
