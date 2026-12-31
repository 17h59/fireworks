# FW Chat — Architecture

App Android 100 % locale pour l'API Fireworks AI. Kotlin + Jetpack Compose, minSdk 34. Aucun cloud hormis les appels d'inférence Fireworks. Injection manuelle via `AppContainer` (pas de Hilt).

## Couches et packages (`app.fwchat.…`)

| Package | Contenu |
|---|---|
| `domain` | Modèles et interfaces (contrat sans dépendance Android) : `Chat`, `Message`, `GenParams`, `ChatRepository`, `ChatEngine`, `FireworksApi`, `BillingRepository`, `ModelPricing`… |
| `data.db`, `data.repo` | Room (chats, messages en arbre, prompts), `ChatRepositoryImpl`, `ThreadLogic` (logique d'arbre pure), sauvegarde ZIP |
| `data.image` | `ImageFileStore` : import, réduction et nettoyage des images jointes |
| `data.net` | `FireworksApiImpl` (OkHttp + SSE, relances 429/5xx avant le flux), `ChatEngineImpl`, `ModelRepositoryImpl`, `BillingRepositoryImpl`, mapping d'erreurs |
| `data.prefs` | `SettingsRepositoryImpl` (DataStore) et clé API chiffrée par Android Keystore (`SecretStore`) |
| `service` | `GenerationService` : service de premier plan tant qu'une génération est en cours |
| `ui.chat` | Écran de chat : liste de messages paresseuse, bloc de réflexion, édition, composer, auto-scroll |
| `ui.common` | Feuilles de choix (modèle, prompt), éditeur de paramètres, badge de coût, dialogue de renommage |
| `ui.markdown` | Parseur markdown incrémental + rendu Compose paresseux (voir [MARKDOWN_API.md](MARKDOWN_API.md)) |
| `ui.prompts` | Modèles de prompts par famille, conseils, écrans de la bibliothèque |
| `ui.settings`, `ui.shell`, `ui.theme` | Réglages (dont dépenses et sauvegarde), navigation/tiroir/onboarding, thème et marque |

Injection manuelle via `AppContainer` (pas de Hilt). Les flux de données vont de Room / DataStore vers des `Flow`
observés par les ViewModels ; la génération vit dans un scope applicatif (`ChatEngine`) et survit à la navigation.

## Sémantique des conversations (branches)

- Un chat est un **arbre** de messages. `parentId = null` ⇒ racine (il peut y en avoir plusieurs si le 1er message est édité avec renvoi). Chemin actif : `Chat.selectedRootId`, puis `Message.selectedChildId` de nœud en nœud. Si un `selectedChildId` est null, on prend l'enfant le plus récent.
- Le prompt système n'est pas un message : c'est un **snapshot** (`systemPromptName/Text`) copié dans le chat à sa création. Irréversible : aucune API pour le modifier. Il est envoyé en premier message `system` à chaque requête ; s'il est null, aucun message `system` n'est envoyé.
- **Modifier sur place** (`editInPlace`) : change le texte, `edited = true`, aucune branche, aucune régénération (message utilisateur ou assistant).
- **Modifier et envoyer** (utilisateur, action principale par défaut) : `editUserAsBranch` crée un frère avec le même parent, le sélectionne, puis l'IA régénère sous ce nouveau message.
- **Régénérer** (assistant) : `addAssistantSibling` : nouvelle réponse sœur, sélectionnée.
- **Flèches `<  2/3  >`** : affichées sous tout message qui a ≥ 2 frères ; `selectSibling` sélectionne le frère ; le contenu en dessous suit les `selectedChildId` mémorisés dans cette branche.
- **Fork** : `fork(chatId, uptoMessageId)` clone le chemin actif racine → message inclus dans un nouveau chat, titre `Fork de <titre>`, mêmes modèle/prompt système/paramètres ; les autres branches et ce qui suit sont écartés.
- **Suppression d'un message** : supprime son sous-arbre ; la sélection du parent retombe sur un frère restant (sinon null).
- **Titre** : vide à la création ; au 1er message utilisateur, déduit de la 1re ligne (≈ 40 caractères). Renommage manuel libre.
- **Streaming** : le texte live vit en mémoire (`ChatEngine.streaming`), la DB est mise à jour par checkpoints (~1/s) et à la fin. Au démarrage, `recoverInterrupted()` marque INTERRUPTED les messages restés STREAMING.
- **Modèle** : propre à chaque chat, modifiable à tout moment. **Paramètres de génération** : un seul jeu **global** persistant (`SettingsRepository.defaultParams`), lu par le moteur à chaque requête ; `Chat.params` n'est conservé qu'à titre de trace (pas de migration) et n'est plus la source de vérité.

## API Fireworks (vérifié avec une vraie clé)

- Liste : `GET https://api.fireworks.ai/v1/accounts/fireworks/models?pageSize=200&pageToken=…` (Bearer). Champs utiles : `name`, `displayName`, `contextLength`, `supportsServerless`, `supportsImageInput`, `supportsTools`, `kind`, `state`. Garder : `supportsServerless == true`, `state == READY`, `kind` ne contient pas `EMBEDDING`, nom ne contient pas `reranker`. (309 modèles listés, ~15 serverless.)
- Chat : `POST https://api.fireworks.ai/inference/v1/chat/completions`, `stream: true`, `stream_options: {include_usage: true}`. Deltas : `content`, `reasoning_content`. Dernier chunk : `usage` (avec `completion_tokens_details.reasoning_tokens`). Fin : `data: [DONE]`.
- Paramètres : `temperature` 0–2, `top_p`, `top_k` 0–100, `min_p`, `max_tokens`, `stop` (4 max), `frequency_penalty`, `presence_penalty`, `repetition_penalty`, `seed`, `reasoning_effort` (`none|low|medium|high|max`).
- Les modèles à raisonnement consomment `max_tokens` (contenu vide + `finish_reason: length` si trop bas) → défaut 16384 et message explicite « coupé pendant la réflexion » quand `content` est vide et `finish_reason == length`.
- Erreurs : 401 → Unauthorized ; 402 → InsufficientCredit ; 429 → RateLimited ; 404 / `NOT_FOUND` sur le modèle → ModelNotFound (⇒ `ModelRepository.refresh()`).
- Modèles serverless connus à ce jour : deepseek-v4p1-flash, ember-1, glm-5p2, glm-5p3, glm-5p3-flash, gpt-oss-120b, inkling, kimi-k3, minimax-m3, nemotron-3-ultra-nvfp4, nemotron-lightning-3p5-30b-a3b, qwen3p8-2p4t-a95b, qwen3p8-max. Un prompt système est respecté par tous (testé).
- **Jamais de clé API dans le dépôt, les tests ou les logs.** Pour les tests live, lire `FW_API_KEY` dans l'environnement.

## Fournisseurs (Fireworks, Featherless, NanoGPT)

- `Provider { FIREWORKS, FEATHERLESS, NANOGPT }` ; le fournisseur d'un chat se **déduit de son modelId** (`accounts/…` = Fireworks, `nanogpt:…` = NanoGPT, sinon Featherless/HuggingFace), sans migration Room. Le moteur utilise la clé et l'API du fournisseur du modèle du chat, quel que soit le mode actif.
- Le préfixe `nanogpt:` est **interne** : les ids NanoGPT (« org/nom ») ressemblent à ceux de Featherless. `apiModelId()` le retire pour la requête, `shortModelName()` pour l'affichage.
- `ChatApi` (`listModels`, `streamChat`, `plan`, `account`) implémenté par `FireworksApiImpl`, `FeatherlessApiImpl` et `NanoGptApiImpl` (socle SSE commun `OpenAiCompatClient`) ; `ProviderApis` route Provider -> API.
- Réglages : `activeProvider`, clé par fournisseur (`secrets/api_key.bin` = Fireworks, `secrets/api_key_featherless.bin`, `secrets/api_key_nanogpt.bin`), modèle par défaut par fournisseur ; prompt système et paramètres de génération globaux. `hasApiKey` = au moins une clé ; si le fournisseur actif perd sa clé, bascule sur un autre qui en a une.
- Featherless : `https://api.featherless.ai/v1`, liste `GET /v1/models?status=active&conversational=true&per_page=1000&page=N` (~7 500 modèles, décodage en flux, cache compact `models_cache_featherless.json`), `GET /v1/plan` (contexte effectif = min(modèle, plan)). `reasoning_effort` est ignoré par Featherless : « Aucun » devient `chat_template_kwargs`. 429 = limite de concurrence.
- `ModelRepository.models` = liste du fournisseur actif ; `modelsFor(p)`, `refresh(p)`, `refreshIfStale(p)`, `plan`/`refreshPlan()`. Facturation (`BillingRepository`) : Fireworks seulement.
- Non censuré : `ModelInfo.uncensored` = catégorie « Uncensored » de NanoGPT, sinon `UncensoredNames` (expression sur le nom). Mots seulement évocateurs exclus (dark, evil, toxic), ainsi que les variantes « cybersecurity », modérées. Filtre `ModelFilter` mémorisé dans les réglages.
- Clés : un champ unique (`ui/common/ApiKeyField`) ; `detectProvider()` reconnaît le préfixe (`fw_`, `rc_`, `sk-nano-`). Format inconnu : l'utilisateur choisit. **Ne jamais essayer une clé auprès de plusieurs services** (ce serait la donner à des tiers). Le sélecteur de service ne liste que ceux qui ont une clé et disparaît s'il n'y en a qu'un.
- NanoGPT : `https://api.nano-gpt.com/api` (hôte API direct ; `nano-gpt.com` peut répondre par une page anti-robot).
  - Liste publique `GET /v1/models?detailed=true` : prix, `reasoning_efforts` et `subscription.included` par modèle. La clé est donc validée par `POST /check-balance`.
  - `GET /subscription/v1/usage` : quota de tokens et `routing.paidSpendPolicyAllowsBalance`. Une clé « abonnement seul » reçoit un 429 `api_key_subscription_only` sur un modèle non inclus : `ModelInfo.availableOnPlan` le signale à l'avance (`applySubscription`).
  - Raisonnement : un niveau non accepté donne un 400, donc `ReasoningEffortMapping` envoie le plus proche accepté, et rien si « Aucun » n'est pas proposé.
  - Erreurs : un 429 avec `failure.retryable: false` n'est jamais relancé ; une erreur en plein flux arrive avec un choix `finish_reason: "error"`.
  - `AccountRepository` (solde + abonnement) : en mémoire, relu à l'ouverture des Réglages et après chaque réponse NanoGPT.

## UX (cibles)

- Écran principal = le chat. Tiroir latéral : « Nouveau chat », recherche par nom, liste des chats (appui long ou menu ⋮ : renommer, dupliquer-fork, supprimer), accès Réglages. Pas de sous-menus imbriqués.
- Nouveau chat : bandeau avec deux pastilles, **modèle** (défaut préchargé) et **prompt système** (défaut préchargé, ou « Aucun »), modifiables **jusqu'à l'envoi du premier message** ; ensuite le prompt est verrouillé (affiché en lecture seule).
- Barre du chat : pastille du modèle (changeable), icône réglages de génération (feuille du bas : température, tokens max, stop, top_p/top_k/min_p, pénalités, seed, raisonnement), menu ⋮.
- Sous chaque message : copier, modifier, (utilisateur) modifier+envoyer, (assistant) régénérer, forker ici, supprimer ; tokens utilisés sur les réponses.
- Thinking : bloc repliable (icône hamburger) au-dessus de la réponse, streamé, 5 lignes max en aperçu + « Tout afficher » ; re-cliquer le hamburger replie complètement.
- Auto-scroll : suit le texte tant que l'utilisateur est tout en bas ; dès qu'il remonte, il est libre ; bouton « ↓ » pour revenir en bas.
- Insets : edge-to-edge, `WindowInsets.systemBars` + `ime` gérés (le champ de saisie ne passe jamais sous la barre de navigation à 3 boutons ni sous le clavier).
- Markdown « transparent » : rendu direct, aucune boîte indiquant du markdown ; seuls les blocs de code ont un fond discret. Très long texte fluide (rendu paresseux par blocs, re-parse incrémental du dernier bloc pendant le streaming).
- Français uniquement en v1.

## Génération, reprise et arrière-plan

- `ChatEngineImpl` : une génération à la fois par chat ; texte live en mémoire (`streaming`, publié ~25 fois/s),
  checkpoints DB ~1/s, finalisation sous `NonCancellable` (`updateStreaming` final puis `finishMessage`).
  `recoverInterrupted()` s'exécute avant toute génération au démarrage.
- Le raisonnement « Aucun » est omis pour les modèles GLM et gpt-oss (`GenParamsCompat`), qui le refusent.
- `GenerationService` (foreground, type `dataSync`) est démarré par l'`AppContainer` dès qu'un chat génère ou
  qu'une question à part est en cours (`ChatEngine.busy()`), pour que le processus ne soit pas gelé quand l'app passe en
  arrière-plan. Il garde le processeur éveillé et s'arrête seul après 1,5 s de repos, ce délai couvrant les enchaînements.
- `EngineEvent.Error` porte le `chatId` : l'UI n'affiche en snackbar que les erreurs du chat visible, et pas celles
  déjà visibles dans le fil.

## Contexte et compactage

- `ContextEstimator` : la dernière requête est **mesurée** (`usage` du service), la prochaine est estimée avec le rapport
  caractères/token observé dans ce chat.
- `CompactionPlanner` choisit la coupe (les derniers échanges restent entiers), `ConversationCompactor` écrit le résumé avec le
  modèle du chat (`CompactionPrompts`, par morceaux si besoin). Table `compactions` (migration 2 → 3) : un résumé est ancré à un
  message, donc propre à sa branche ; les messages ne sont jamais modifiés. Le prompt système reste intact, le résumé part dans
  le premier tour utilisateur.

## Question à part (`/btw`)

- `ChatEngine.aside` rend un flux et n'écrit rien (ni base, ni titre, ni compteur), sauf les modifications demandées, ci-dessous. `AsideController` (ViewModel) garde l'échange
  en mémoire tant que la feuille est ouverte.
- La requête est celle du chat (prompt système, résumé, fil, images) suivie de l'aparté ; la consigne « hors personnage » est
  dans le tour utilisateur. Une réponse en cours dans le chat est citée dans ce tour, jamais envoyée comme tour d'assistant.
- Contexte plein : les plus anciens messages sont omis pour cette requête seulement, sans compacter le chat.

### Modifications par `/btw`

- `EditDesk` (domaine) est une copie de travail du fil actif, numérotée de 1 à N, 0 = le résumé. `EditSession` y branche les outils
  `find_in_conversation`, `read_messages`, `edit_messages`, `rewrite_message`. Rien n'est écrit avant la fin : `apply` prend le chat
  (il attend la fin d'une génération ou d'un compactage), demande `AsideAsk.mayApply` (atomique avec Stop), puis
  `ChatRepository.applyEdits` écrit tout dans une transaction. Un texte changé entre-temps est laissé tel quel.
- `LooseText` retrouve un passage à la typographie près (apostrophes, guillemets, espaces, accents combinants) ; une occurrence
  multiple ou introuvable est refusée avec une aide. Une grosse suppression doit être confirmée par un second appel.
- Quand le modèle pense avoir fini, `EditSession.review` lui fait relire ses changements et, si la demande est large, les messages
  qu'il n'a jamais lus en entier (150 000 caractères au plus ; au-delà le lot est marqué `partial`). 40 tours et 150 appels au plus.
  Quand la place manque, les anciens résultats d'outils sont retirés et le début de l'historique n'est plus joint.
- Modèle sans outils : si la demande peut viser un changement (`AsideText.mayAskChange`), un appel le confirme, puis `TextEditor`
  relit le fil par morceaux avec des blocs AVANT / APRES (`EditProtocol`) et fait une passe de vérification. Réponse illisible =
  rien n'est appliqué.
- **Injection de prompt** : dès qu'une réponse a consulté le web, les modifications sont refusées, sauf si la question de
  l'utilisateur demande elle-même un changement. Le texte d'une page ne compte jamais comme une demande.
- Tables `edit_batches` et `message_edits` (migration 4 → 5) : textes avant / après, marque `edited` et `updatedAt` d'origine, donc
  une annulation est exacte. L'état affiché (`EditState`) se déduit du texte actuel. Les 20 derniers lots par chat sont gardés ;
  suppression en cascade avec le chat, par message avec `deleteSubtree`. Ni copiés par `fork`, ni sauvegardés : c'est un
  historique local, pas du contenu, et il garderait deux copies de plus de chaque texte corrigé.
- Un résumé corrigé dans le même lot reste valable ; un message rétabli après un résumé écrit d'après le texte modifié le marque
  comme dépassé.

## Recherche web

- `WebTools` (domaine) isole le service ; `ExaWebTools` appelle le serveur MCP public d'Exa, un appel à la fois, avec une seule
  relance sur 429. Seuls la requête ou l'adresse partent.
- `WebSession` (une par réponse) décrit `web_search` et `read_page`, exécute les appels et limite à 6 appels et 4 tours. Date et
  règles de citation sont dans la description des outils, **jamais** dans le prompt système. Globe éteint, les requêtes sont
  identiques à l'octet près à celles d'avant.
- **Injection de prompt** : les résultats sont balisés comme données non fiables, et `UrlGate` n'autorise que les adresses vues
  dans une recherche ou écrites par toi, sans adresse locale. Une page piégée ne peut donc pas faire sortir un texte du chat
  dans une adresse inventée. Elle peut encore influencer les mots d'une recherche suivante.
- Modèle sans outils, ou service qui les refuse : un appel court choisit la recherche, et les résultats rejoignent la requête.
- `messages.web` (migration 3 → 4) garde recherches et sources ; les résultats ne sont pas renvoyés aux tours suivants.

## Images

- **Stockage** : `ImageFileStore` écrit des JPEG immuables `filesDir/images/<uuid>.jpg` (grand côté 1568 px, qualité 85,
  réencodés donc sans métadonnées). Room ne garde que les noms, dans l'ordre (`messages.images`, migration 1 → 2). Une bande
  de rapport ≥ 3 est découpée avec un léger recouvrement.
- **Partage** : branches et forks désignent les mêmes fichiers. Après une suppression, `ChatRepositoryImpl.releaseImages`
  n'efface que les noms qu'aucun message n'utilise plus. Les images de brouillons abandonnés sont nettoyées au démarrage,
  avant toute génération, après 3 jours.
- **Requête** : `content` reste une chaîne sans image, sinon un tableau de parties `text` / `image_url`. Le JSON contient un
  jeton par image ; `ImageBody` le remplace à l'écriture par le fichier encodé en base64, par blocs. Délais allongés
  (180 s par écriture, 300 s sans réponse).
- **Limites** (`Provider.imageLimits`) : elles portent sur la requête entière, historique compris. NanoGPT 24 Mo (32 Mio
  documentés sur `api.nano-gpt.com`, mais environ 4,5 Mo sur `nano-gpt.com`), Fireworks 9 Mo et 120 images (10 Mo documentés),
  Featherless pareil par prudence. `ImageBudget` baisse la qualité, puis la taille (plancher 1200 px, qualité 50), puis retire
  les images les plus anciennes (`ChatEngine.droppedImages`). Un message qui ne tient pas seul n'est jamais envoyé en partie.
- Une image non transmise (modèle sans vision, trop lourde, fichier absent) est remplacée par une mention entre crochets.
  Fiche de modèle inconnue : les images partent, le serveur tranche.
- **Sauvegarde** (version 2) : ZIP `sauvegarde.json` + `images/<nom>`. À l'import, seuls les noms `<uuid>.jpg` sont acceptés,
  avec un plafond de taille ; un JSON seul (version 1) reste lisible.

## Coûts (`BillingRepository`, `ModelPricing`)

- Fireworks n'a aucune API de prix : table codée en dur et datée (`domain/ModelPricing.kt`), paliers `$`–`$$$$`. NanoGPT : prix de son API, mêmes paliers.
- Dépenses du mois : `GET /v1/accounts` (id du compte, l'e-mail n'est jamais conservé) puis
  `GET /v1/{compte}/quotas/monthly-spend-usd` (`usage`). Le crédit n'est pas exposé par l'API : estimation =
  solde saisi par l'utilisateur − dépenses depuis la saisie (`billing/summary` si le mois a changé).
- Rafraîchi à l'ouverture des Réglages et à la fin de chaque génération (≥ 5 s entre deux requêtes).

## Choix de conception notables

- **Prompt système figé** : copié dans le chat à sa création, aucune API ne permet de le modifier.
- **Streaming performant** : seuls les blocs markdown *fermés* sont des items de `LazyColumn` ; le dernier bloc ouvert
  est rendu dans un item « live » ; le fil observé ignore les checkpoints de contenu des messages en cours.
- **Aperçu de la réflexion** : un `Text(maxLines = 5)` sur le début du texte (pas de layout personnalisé : un rognage
  mal placé avait fait déborder le texte sur les éléments voisins).
- **Sécurité** : clé API chiffrée (AES-GCM/Keystore), `allowBackup=false`, HTTPS seulement, aucune clé en dur
  (les tests live lisent `FW_API_KEY`).
