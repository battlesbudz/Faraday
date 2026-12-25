# Freefall Slice A privacy release gate

Run these unit gates for the native Faraday slice. Each item names the test that must cover it.

- [ ] Password fields never retain text, content description, descendant label, or hint in sanitized tree records; other-app nodes are excluded from an operated target. Gate: `PrivacyReleaseGateTest.passwordNodesAndOtherAppTargetsAreRemovedBeforeUse`.
- [ ] Typed text is represented by length/kind only in recipe evidence and diagnostics. Gate: `RecipeEngineTest.privacyEvidenceMasksApprovedSendAndRecordsSparseTiming`.
- [ ] Recipient, body, query, and userText values are masked in diagnostics, JSON, trace export, and restored legacy entries. Gate: `DiagnosticRecorderTest.allRecorderAndExportSurfacesMaskPersonalValuesAndRestoreLegacyEntries` and `PrivacyReleaseGateTest.maskerRecorderAndRecipeEvidenceShareThePrivacyBoundary`.
- [ ] Email, phone, and OTP values are masked while ordinary words and structural values remain readable. Gate: `PersonalContentMaskerTest.masksEmailPhoneOtpAndSendProse` and `PersonalContentMaskerTest.ordinaryWordsAndStructuralNumbersSurvive`.
- [ ] Sensitive and personal recipe slots expose length only and no hash. Gate: `RecipeEngineTest.personalAndSensitiveRecipeInputsAreLengthOnly`.
- [ ] Approval receives the exact recipient and body, and decline produces no send dispatch. Gate: `RecipeEngineTest.privacyEvidenceMasksApprovedSendAndRecordsSparseTiming` and `RecipeEngineTest.declinedSendHasNoDispatchTimingAndNeverTapsSend`.
- [ ] Stage timing reports only observed edges; approval wait is separate from execution, and missing stages are absent. Gate: `StageTimingTest` and `RecipeEngineTest.privacyEvidenceMasksApprovedSendAndRecordsSparseTiming`.

Release coverage boundary: this slice is native Faraday only. Bridge and door paths are outside this checklist. There are no new models, cloud calls, or stored coordinates.
