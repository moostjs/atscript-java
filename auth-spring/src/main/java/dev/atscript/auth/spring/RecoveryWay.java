package dev.atscript.auth.spring;

/** How someone who has forgotten their password shows who they are. */
public enum RecoveryWay {
  /** With a code they type in. */
  CODE,

  /** With a link they open. */
  LINK,

  /** They choose. */
  CHOICE
}
