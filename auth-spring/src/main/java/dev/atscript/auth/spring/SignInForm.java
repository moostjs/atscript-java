package dev.atscript.auth.spring;

import dev.atscript.AtGraph;
import dev.atscript.AtNode;

/** The forms users are shown. They are those of {@code @aooth/auth-moost}. */
public enum SignInForm {
  LOGIN("LoginCredentialsForm"),
  NEW_PASSWORD("SetPasswordForm"),
  CHANGE_PASSWORD("ChangePasswordForm"),
  EMAIL("AskEmailForm"),
  PHONE("AskPhoneForm"),
  CODE("PincodeForm"),
  APP_CODE("MfaCodeForm"),
  /** A passkey as the second factor. */
  PASSKEY("PasskeyCheckForm"),
  CHOOSE_FACTOR("Select2faForm"),

  /** A recovery code in place of the second factor. */
  RECOVERY_CODE("RecoveryCodeForm"),

  /** The new recovery codes, to be written down. */
  NEW_RECOVERY_CODES("SaveRecoveryCodesForm"),

  /** Shown after a sign-in with a recovery code when few are left. */
  FEW_RECOVERY_CODES("RecoveryCodesLeftForm"),
  NEW_FACTOR("EnrollPickMethodForm"),
  NEW_FACTOR_ADDRESS("EnrollAddressForm"),
  NEW_FACTOR_APP("EnrollTotpQrForm"),
  NEW_FACTOR_CODE("EnrollConfirmForm"),
  NEW_PASSKEY("EnrollPasskeyForm"),

  /** For {@link AtSignIn#offersPasskey}. */
  PASSKEY_OFFER("OfferPasskeyForm"),
  TERMS("TermsBumpForm"),
  SESSION_LIMIT("ConcurrencyLimitForm"),
  FACTORS("ManageMfaForm"),
  REMOVE_FACTOR("RemoveMfaConfirmForm"),
  PASSWORD_AGAIN("PasswordReauthForm"),
  SEND_CODE("StepUpConfirmForm"),
  RECOVERY("EmailIdentifierForm"),
  RECOVERY_WAY("RecoveryModeSelectForm"),
  LINK("MagicLinkRequestForm"),
  LINK_OPENED("MagicLinkConfirmForm"),
  SIGN_UP("SignupForm"),

  /** For {@link AtSignIn#signsUpWithUsername}. An app's own {@link #SIGN_UP} is used here too. */
  SIGN_UP_USERNAME("SignupUsernameForm"),
  INVITATION("InviteForm"),
  USERNAME("InviteChooseUsernameForm");

  private static final class Bundled {
    static final AtGraph GRAPH = AtGraph.load(SignInForm.class, "forms.json");
  }

  private final String type;

  SignInForm(String type) {
    this.type = type;
  }

  AtNode bundled() {
    return Bundled.GRAPH.type("forms.as", type);
  }
}
