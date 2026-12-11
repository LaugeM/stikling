// The texts of Clerk's sign-in box in Danish: the sign-in and sign-up parts of da-DK in
// @clerk/localizations 4.29.3 (MIT, see LICENSE), with a few it lacks added. account.js loads it when
// the app is in Danish.

export default {
    "locale": "da-DK",
    "backButton": "Tilbage",
    "dates": {
        "lastDay": "I går: {{ date | timeString('en-US') }}",
        "next6Days": "{{ date | weekday('en-US','long') }} kl. {{ date | timeString('en-US') }}",
        "nextDay": "I morgen: {{ date | timeString('en-US') }}",
        "numeric": "{{ date | numeric('en-US') }}",
        "previous6Days": "Sidste {{ date | weekday('en-US','long') }} kl. {{ date | timeString('en-US') }}",
        "sameDay": "I dag: {{ date | timeString('en-US') }}"
    },
    "dividerText": "eller",
    "footerActionLink__useAnotherMethod": "Brug en anden metode",
    "footerPageLink__help": "Hjælp",
    "footerPageLink__privacy": "Privatliv",
    "footerPageLink__terms": "Vilkår",
    "formButtonPrimary": "Fortsæt",
    "formButtonPrimary__verify": "Verificer",
    "formFieldAction__forgotPassword": "Glemt adgangskode?",
    "formFieldAction__hidePassword": "Skjul adgangskode",
    "formFieldAction__showPassword": "Vis adgangskode",
    "formFieldError__matchingPasswords": "Adgangskoderne matcher.",
    "formFieldError__notMatchingPasswords": "Adgangskoderne matcher ikke.",
    "formFieldError__verificationLinkExpired": "Bekræftelseslinket er udløbet. Venligst anmod om et nyt link.",
    "formFieldHintText__optional": "Valgfri",
    "formFieldInputPlaceholder__backupCode": "Indtast sikkerhedskode",
    "formFieldInputPlaceholder__emailAddress": "Indtast e-mailadresse",
    "formFieldInputPlaceholder__emailAddress_username": "Indtast e-mailadresse eller brugernavn",
    "formFieldInputPlaceholder__emailAddresses": "Indtast eller indsæt en eller flere e-mailadresser, adskilt af mellemrum eller kommaer",
    "formFieldInputPlaceholder__firstName": "Indtast fornavn",
    "formFieldInputPlaceholder__lastName": "Indtast efternavn",
    "formFieldInputPlaceholder__password": "Indtast adgangskode",
    "formFieldInputPlaceholder__phoneNumber": "Indtast telefonnummer",
    "formFieldInputPlaceholder__username": "Indtast brugernavn",
    "formFieldLabel__backupCode": "Sikkerhedskode",
    "formFieldLabel__confirmPassword": "Bekræft adgangskode",
    "formFieldLabel__currentPassword": "Nuværende adgangskode",
    "formFieldLabel__emailAddress": "E-mailadresse",
    "formFieldLabel__emailAddress_username": "E-mailadresse eller brugernavn",
    "formFieldLabel__emailAddresses": "E-mailadresser",
    "formFieldLabel__firstName": "Fornavn",
    "formFieldLabel__lastName": "Efternavn",
    "formFieldLabel__newPassword": "Ny adgangskode",
    "formFieldLabel__passkeyName": "Navn på adgangsnøgle",
    "formFieldLabel__password": "Adgangskode",
    "formFieldLabel__phoneNumber": "Telefonnummer",
    "formFieldLabel__signOutOfOtherSessions": "Log ud af alle andre enheder",
    "formFieldLabel__username": "Brugernavn",
    "lastAuthenticationStrategy": "Sidst brugt",
    "maintenanceMode": "Vedligeholdelsestilstand",
    "signIn": {
        "accountSwitcher": {
            "action__addAccount": "Tilføj konto",
            "action__signOutAll": "Log ud af alle konti",
            "subtitle": "Vælg den konto, du ønsker at fortsætte med.",
            "title": "Vælg en konto"
        },
        "alternativeMethods": {
            "actionLink": "Få hjælp",
            "actionText": "Har du ingen af disse?",
            "blockButton__backupCode": "Brug en backup-kode",
            "blockButton__emailCode": "Send kode til {{identifier}}",
            "blockButton__emailLink": "Send link til {{identifier}}",
            "blockButton__passkey": "Brug en adgangsnøgle",
            "blockButton__password": "Log ind med adgangskode",
            "blockButton__phoneCode": "Send kode til {{identifier}}",
            "blockButton__totp": "Brug din godkendelsesapp",
            "getHelp": {
                "blockButton__emailSupport": "E-mail support",
                "content": "Hvis du har problemer med at logge ind på din konto, skal du sende en e-mail til os, og vi vil samarbejde med dig om at genoprette adgang så hurtigt som muligt.",
                "title": "Få hjælp"
            },
            "subtitle": "Oplever du problemer? Du kan bruge en af disse metoder til at logge ind.",
            "title": "Brug en anden metode"
        },
        "backupCodeMfa": {
            "subtitle": "Fortsæt til {{applicationName}}",
            "title": "Indtast en backup-kode"
        },
        "emailCode": {
            "formTitle": "Bekræftelseskode",
            "resendButton": "Send kode igen",
            "subtitle": "Fortsæt til {{applicationName}}",
            "title": "Tjek din email"
        },
        "emailCodeMfa": {
            "formTitle": "Tjek din email",
            "resendButton": "Modtog du ikke en kode? Send igen",
            "subtitle": "Fortsæt til {{applicationName}}",
            "title": "Tjek din email"
        },
        "emailLink": {
            "clientMismatch": {
                "subtitle": "Klient uoverensstemmelse. Prøv igen.",
                "title": "Dette bekræftelseslink er ugyldigt på denne enhed"
            },
            "expired": {
                "subtitle": "Vend tilbage til den oprindelige fane for at fortsætte.",
                "title": "Dette bekræftelseslink er udløbet"
            },
            "failed": {
                "subtitle": "Vend tilbage til den oprindelige fane for at fortsætte.",
                "title": "Dette bekræftelseslink er ugyldigt"
            },
            "formSubtitle": "Brug bekræftelseslinket sendt til din e-mail",
            "formTitle": "Bekræftelseslink",
            "loading": {
                "subtitle": "Du vil snart blive viderestillet",
                "title": "Logger ind..."
            },
            "resendButton": "Send link igen",
            "subtitle": "Fortsæt til {{applicationName}}",
            "title": "Tjek din email",
            "unusedTab": {
                "title": "Du kan lukke denne fane"
            },
            "verified": {
                "subtitle": "Du vil snart blive viderestillet",
                "title": "Vellykket log ind"
            },
            "verifiedSwitchTab": {
                "subtitle": "Vend tilbage til den oprindelige fane for at fortsætte",
                "subtitleNewTab": "Vend tilbage til den nyligt åbnede fane for at fortsætte",
                "titleNewTab": "Logget ind på anden fane"
            }
        },
        "emailLinkMfa": {
            "formSubtitle": "Brug bekræftelseslinket, der er sendt til din e-mail",
            "resendButton": "Har du ikke modtaget linket? Send igen",
            "subtitle": "for at fortsætte til {{applicationName}}",
            "title": "Tjek din e-mail"
        },
        "forgotPassword": {
            "formTitle": "Nulstil adgangskode",
            "resendButton": "Modtog du ikke en kode? Send igen",
            "subtitle": "for at nulstille din adgangskode",
            "subtitle_email": "Indtast først koden sendt til din e-mailadresse",
            "subtitle_phone": "Indtast først koden sendt til din telefon",
            "title": "Nulstil adgangskode"
        },
        "forgotPasswordAlternativeMethods": {
            "blockButton__resetPassword": "Nulstil din adgangskode",
            "label__alternativeMethods": "Eller, log ind med en anden metode",
            "title": "Glemt Adgangskode?"
        },
        "newDeviceVerificationNotice": "Du logger ind fra en ny enhed. Vi beder om verifikation for at holde din konto sikker.",
        "noAvailableMethods": {
            "message": "Kan ikke fortsætte med login. Der er ingen tilgængelige godkendelsesfaktorer.",
            "subtitle": "En fejl opstod",
            "title": "Kan ikke logge ind"
        },
        "passkey": {
            "subtitle": "Brug adgangsnøgle til at logge ind.",
            "title": "Adgangsnøgle"
        },
        "password": {
            "actionLink": "Brug en anden metode",
            "subtitle": "Fortsæt til {{applicationName}}",
            "title": "Indtast din adgangskode"
        },
        "passwordPwned": {
            "title": "Sikkerhedsadvarsel"
        },
        "phoneCode": {
            "formTitle": "Bekræftelseskode",
            "resendButton": "Send kode igen",
            "subtitle": "gå videre til {{applicationName}}",
            "title": "Tjek din telefon"
        },
        "phoneCodeMfa": {
            "formTitle": "Bekræftelseskode",
            "resendButton": "Send kode igen",
            "title": "Tjek din telefon"
        },
        "resetPassword": {
            "formButtonPrimary": "Nulstil Adgangskode",
            "requiredMessage": "Af sikkerhedsmæssige årsager er det nødvendigt at nulstille din adgangskode.",
            "successMessage": "Din adgangskode blev ændret med succes. Logger dig ind, vent venligst et øjeblik.",
            "title": "Indstil ny adgangskode"
        },
        "resetPasswordMfa": {
            "detailsLabel": "Vi skal bekræfte din identitet, før du nulstiller din adgangskode."
        },
        "start": {
            "actionLink": "Tilmeld dig",
            "actionLink__use_email": "Brug email",
            "actionLink__use_email_username": "Brug email eller brugernavn",
            "actionLink__use_passkey": "Brug adgangsnøgle",
            "actionLink__use_phone": "Brug telefon",
            "actionLink__use_username": "Brug brugernavn",
            "actionText": "Ingen konto?",
            "subtitle": "Fortsæt til {{applicationName}}",
            "title": "Log ind",
            "titleCombined": "Fortsæt til {{applicationName}}"
        },
        "totpMfa": {
            "formTitle": "Bekræftelseskode",
            "title": "Totrinsbekræftelse"
        },
        "web3Solana": {
            "subtitle": "Vælg en wallet nedenfor for at logge ind",
            "title": "Log ind med Solana"
        },
        "protectCheck": {
            "title": "Bekræfter din anmodning",
            "subtitle": "Vent et øjeblik, mens vi bekræfter din anmodning.",
            "loading": "Indlæser…",
            "retryButton": "Prøv igen"
        },
        "passwordCompromised": {
            "title": "Adgangskoden er ikke sikker"
        }
    },
    "signInEnterPasswordTitle": "Indtast din adgangskode",
    "signUp": {
        "continue": {
            "actionLink": "Log ind",
            "actionText": "Har du en konto?",
            "subtitle": "Fortsæt til {{applicationName}}",
            "title": "Udfyld manglende felter"
        },
        "emailCode": {
            "formSubtitle": "Indtast bekræftelseskoden sendt til din e-mailadresse",
            "formTitle": "Bekræftelseskode",
            "resendButton": "Send kode igen",
            "subtitle": "Fortsæt til {{applicationName}}",
            "title": "Bekræft din email"
        },
        "emailLink": {
            "clientMismatch": {
                "subtitle": "Klient uoverensstemmelse. Prøv igen.",
                "title": "Klient fejl"
            },
            "formSubtitle": "Brug bekræftelseslinket sendt til din e-mailadresse",
            "formTitle": "Bekræftelseslink",
            "loading": {
                "title": "Tilmelding..."
            },
            "resendButton": "Send link igen",
            "subtitle": "Fortsæt til {{applicationName}}",
            "title": "Bekræft din email",
            "verified": {
                "title": "Vellykket tilmelding"
            },
            "verifiedSwitchTab": {
                "subtitle": "Vend tilbage til den nyligt åbnede fane for at fortsætte",
                "subtitleNewTab": "Vend tilbage til forrige fane for at fortsætte",
                "title": "E-mail er bekræftet"
            }
        },
        "phoneCode": {
            "formSubtitle": "Indtast bekræftelseskoden sendt til dit telefonnummer",
            "formTitle": "Bekræftelseskode",
            "resendButton": "Send kode igen",
            "subtitle": "Fortsæt til {{applicationName}}",
            "title": "Bekræft din telefon"
        },
        "start": {
            "actionLink": "Log ind",
            "actionLink__use_email": "Brug email",
            "actionLink__use_phone": "Brug telefon",
            "actionText": "Har du en konto?",
            "subtitle": "Fortsæt til {{applicationName}}",
            "subtitleCombined": "Fortsæt til {{applicationName}}",
            "title": "Opret din konto",
            "titleCombined": "Opret din konto"
        },
        "web3Solana": {
            "subtitle": "Vælg en wallet nedenfor for at tilmelde dig",
            "title": "Tilmeld dig med Solana"
        },
        "protectCheck": {
            "title": "Bekræfter din anmodning",
            "subtitle": "Vent et øjeblik, mens vi bekræfter din anmodning.",
            "loading": "Indlæser…",
            "retryButton": "Prøv igen"
        }
    },
    "socialButtonsBlockButton": "Fortsæt med {{provider|titleize}}",
    "unstable__errors": {
        "avatar_file_size_exceeded": "Filstørrelsen overskrider den maksimale grænse på 10 MB. Vælg venligst en mindre fil.",
        "avatar_file_type_invalid": "Filtypen understøttes ikke. Upload venligst et JPG-, PNG-, GIF- eller WEBP-billede.",
        "captcha_invalid": "Tilmelding mislykkedes på grund af fejlede sikkerhedsvalideringer. Opdater siden for at prøve igen, eller kontakt support for yderligere assistance.",
        "captcha_unavailable": "Tilmelding mislykkedes på grund af fejlet botvalidering. Opdater siden for at prøve igen, eller kontakt support for yderligere assistance.",
        "form_code_incorrect": "Koden er forkert.",
        "form_email_address_blocked": "Midlertidige e-mailtjenester understøttes ikke. Brug venligst din almindelige e-mailadresse til at oprette en konto.",
        "form_identifier_exists__email_address": "E-mailadressen er allerede i brug.",
        "form_identifier_exists__phone_number": "Telefonnummeret er allerede i brug.",
        "form_identifier_exists__username": "Brugernavnet er allerede i brug.",
        "form_identifier_not_found": "Vi kunne ikke finde en konto med disse detaljer.",
        "form_param_format_invalid": "Formatet er ugyldigt.",
        "form_param_format_invalid__email_address": "E-mailadressen skal være en gyldig e-mailadresse.",
        "form_param_format_invalid__phone_number": "Telefonnummeret skal være i et gyldigt internationalt format.",
        "form_param_max_length_exceeded__first_name": "Fornavnet må ikke overstige 256 tegn.",
        "form_param_max_length_exceeded__last_name": "Efternavnet må ikke overstige 256 tegn.",
        "form_param_max_length_exceeded__name": "Navnet må ikke overstige 256 tegn.",
        "form_param_nil": "Dette felt kan ikke være tomt.",
        "form_password_incorrect": "Adgangskoden er forkert.",
        "form_password_length_too_short": "Adgangskoden er for kort.",
        "form_password_not_strong_enough": "Adgangskoden er ikke stærk nok.",
        "form_password_or_identifier_incorrect": "Adgangskoden eller e-mailadressen er forkert. Prøv igen eller brug en anden metode.",
        "form_password_pwned": "Adgangskoden er blevet kompromitteret.",
        "form_password_pwned__sign_in": "Din adgangskode er blevet kompromitteret, vælg en ny.",
        "form_password_size_in_bytes_exceeded": "Din adgangskode har overskredet det maksimalt tilladte antal bytes, forkort den eller fjern nogle specialtegn.",
        "form_password_validation_failed": "Forkert adgangskode.",
        "form_username_invalid_character": "Brugernavnet indeholder ugyldige tegn.",
        "form_username_invalid_length": "Brugernavnet har en ugyldig længde.",
        "form_username_needs_non_number_char": "Dit brugernavn skal indeholde mindst ét ikke-numerisk tegn.",
        "identification_deletion_failed": "Du kan ikke slette din sidste identifikation.",
        "not_allowed_access": "E-mailadressen eller telefonnummeret er ikke tilladt at tilmelde sig. Dette kan skyldes brug af '+', '=', '#' eller '.' i din e-mail-adresse, ved at bruge et domæne, der er forbundet med en midlertidig e-mail-tjeneste, eller ved at blive eksplicit blokeret. Hvis du mener, at dette er en fejl, bedes du kontakte support.",
        "passkey_already_exists": "Adgangsnøgle findes allerede.",
        "passkey_not_supported": "Adgangsnøgler understøttes ikke på denne enhed.",
        "passkey_pa_not_supported": "Adgangsnøgler understøttes ikke på dette styresystem.",
        "passkey_registration_cancelled": "Registrering af adgangsnøgle blev annulleret.",
        "passkey_retrieval_cancelled": "Hentning af adgangsnøgle blev annulleret.",
        "passwordComplexity": {
            "maximumLength": "mindre end {{length}} tegn",
            "minimumLength": "{{length}} eller flere tegn",
            "requireLowercase": "et lille bogstav",
            "requireNumbers": "et tal",
            "requireSpecialCharacter": "et specialtegn",
            "requireUppercase": "et stort bogstav",
            "sentencePrefix": "Din adgangskode skal indeholde"
        },
        "password_confirmation_attempt_remaining": "Forkert adgangskode. Du har 1 forsøg tilbage.",
        "password_confirmation_attempts_remaining": "Forkert adgangskode. Du har {{remainingAttempts}} forsøg tilbage.",
        "password_confirmation_session_ended": "Din session er afsluttet, fordi du har nået grænsen for forsøg på at bekræfte adgangskoden. Din konto er låst. Kontakt support for at få den låst op.",
        "phone_number_exists": "Dette telefonnummer er allerede taget. Prøv et andet.",
        "session_exists": "Du er allerede logget ind.",
        "web3_signature_request_rejected": "Du har afvist signaturanmodningen. Prøv igen for at fortsætte.",
        "web3_solana_signature_generation_failed": "Der opstod en fejl under generering af signaturen. Prøv igen for at fortsætte.",
        "zxcvbn": {
            "couldBeStronger": "Din adgangskode virker, men kunne være stærkere. Prøv at tilføje flere tegn.",
            "goodPassword": "Din adgangskode opfylder alle nødvendige krav.",
            "notEnough": "Din adgangskode er ikke stærk nok.",
            "suggestions": {
                "allUppercase": "Brug store bogstaver på nogle, men ikke alle bogstaver.",
                "anotherWord": "Tilføj flere ord, der er mindre almindelige.",
                "associatedYears": "Undgå år, der er forbundet med dig.",
                "capitalization": "Brug store bogstaver på mere end det første bogstav.",
                "dates": "Undgå datoer og år, der er forbundet med dig.",
                "l33t": "Undgå forudsigelige bogstavsubstitutioner som '@' for 'a'.",
                "longerKeyboardPattern": "Brug længere tastaturmønstre og skift retning flere gange.",
                "noNeed": "Du kan oprette stærke adgangskoder uden at bruge symboler, tal eller store bogstaver.",
                "pwned": "Hvis du bruger denne adgangskode andre steder, bør du ændre den.",
                "recentYears": "Undgå nylige årstal.",
                "repeated": "Undgå gentagne ord og tegn.",
                "reverseWords": "Undgå omvendte stavemåder af almindelige ord.",
                "sequences": "Undgå almindelige tegnsekvenser.",
                "useWords": "Brug flere ord, men undgå almindelige sætninger."
            },
            "warnings": {
                "common": "Dette er en almindeligt brugt adgangskode.",
                "commonNames": "Almindelige navne og efternavne er nemme at gætte.",
                "dates": "Datoer er nemme at gætte.",
                "extendedRepeat": "Gentagne tegnmønstre som \"abcabcabc\" er nemme at gætte.",
                "keyPattern": "Korte tastaturmønstre er nemme at gætte.",
                "namesByThemselves": "Enkeltstående navne eller efternavne er nemme at gætte.",
                "pwned": "Din adgangskode er blevet eksponeret af et databrud på internettet.",
                "recentYears": "Nylige årstal er nemme at gætte.",
                "sequences": "Almindelige tegnsekvenser som \"abc\" er nemme at gætte.",
                "similarToCommon": "Dette ligner en almindeligt brugt adgangskode.",
                "simpleRepeat": "Gentagne tegn som \"aaa\" er nemme at gætte.",
                "straightRow": "Lige rækker af taster på dit tastatur er nemme at gætte.",
                "topHundred": "Dette er en ofte brugt adgangskode.",
                "topTen": "Dette er en meget brugt adgangskode.",
                "userInputs": "Der bør ikke være nogen personlige eller sidespecifikke data.",
                "wordByItself": "Enkeltstående ord er nemme at gætte."
            }
        }
    },
    "formFieldInputPlaceholder__signUpPassword": "Vælg en adgangskode",
    "formFieldInput__emailAddress_format": "Skriv den sådan her: navn@eksempel.dk",
    "identityPreviewEditButton__emailAddress": "Rediger e-mailadresse",
    "socialButtonsBlockButtonManyInView": "{{provider|titleize}}"
};
