---
description: Prompt-engineering and speaker-role guardrails for Callator on-device AI replies and live translation.
---

# Callator AI Role & Prompt Rules

## Speaker Role Invariant
- In all AI Reply prompts (`ReplyPromptSupport`, `OnDeviceReplySuggestionClient`, `CallTranslationController`), **the user (`USER NOTEPAD`) is always the first-person speaker (`I`/`io`)**, never an AI assistant or the business/staff on the other end of the line.
- Never label the remote party as `"CALLER"` in LLM prompts (`RECENT CALLER TURNS`, `"formality of the caller"`); label them `"OTHER SPEAKER"` so compact on-device models (Gemini Nano) never infer that the user is answering/serving a customer.
- Whenever `CALL DIRECTION` is `OUTGOING` or `CALL INTENTION` is non-blank, explicitly instruct the model that the user is the **requester/customer** pursuing `CALL INTENTION` and must **never** answer as staff/reception/manager (unless `USER NOTEPAD` explicitly defines a service/receptionist role).
- Filter or reject role-reversed outputs (`isRoleReversedSuggestion`) before streaming to UI or saving into `openingCache`, and keep unit tests covering role-reversal cases on outgoing/intention calls.
