# FW Chat

Une application Android de chat pour **[Fireworks AI](https://fireworks.ai)**, **[Featherless](https://featherless.ai)**
et **[NanoGPT](https://nano-gpt.com)**.
Simple, rapide, et **100 % locale** : tes conversations, tes prompts et tes clés API restent sur ton
téléphone. Aucun serveur intermédiaire, aucun compte : seules les requêtes d'inférence partent vers le fournisseur choisi.

> Kotlin · Jetpack Compose · Material 3 · Room · Android 14+ (testé sur Android 15)

## Pourquoi

Le playground de Fireworks est limité et peu confortable. FW Chat donne accès à **tous les modèles
utilisables directement** (serverless), avec un vrai confort de chat : historique, branches, prompts système,
paramètres de génération, raisonnement visible, coûts.

## Fonctionnalités

**Conversations**
- Chats sauvegardés, **renommables**, **recherchables par nom**, repris là où tu les as laissés.
- **Branches** : modifie un message et renvoie-le, l'IA régénère et une branche est créée (`‹ 2/3 ›` pour naviguer).
  Même chose en régénérant une réponse. « Enregistrer » modifie sur place, sans régénérer ni brancher.
- **Fork** depuis n'importe quel message (« Nouveau chat à partir d'ici ») et duplication d'un chat.
- Actions sous chaque message : copier, modifier, régénérer, nouveau chat à partir d'ici, supprimer.
- **Images** : jusqu'à 50 par message pour les modèles compatibles (« vision »), dans l'ordre choisi. De quoi faire lire
  un chapitre de BD à l'IA. Visionneuse plein écran avec zoom.
- **Recherche web** : bouton globe à côté du champ (désactivé par défaut). L'IA cherche et lit des pages quand c'est utile,
  avec ses **sources** sous la réponse. Marche avec tous les services, même pour les modèles sans outils.
- **Question à part** : `/btw ta question` interroge l'IA sur la conversation sans rien y ajouter, même pendant qu'elle répond.
  Elle peut aussi **corriger les messages déjà écrits** (« ce personnage ne doit pas fumer, enlève-le partout »), avec retour en arrière.
- **Sélection de texte** : appui long sur un mot, à même la conversation ; les poignées traversent paragraphes, listes, tableaux et code, et font défiler.
- **Compteur de contexte** : tokens lus et écrits sous chaque réponse, et jauge de remplissage au-dessus du champ.
- **Compactage** : quand un chat devient long, l'IA résume le début et garde les derniers échanges mot pour mot. Un mode
  **Histoire** conserve la trame, les personnages et le style. Automatique au plafond, ou plus tôt si tu l'actives.
- Sauvegarde et restauration de tout (chats, images, prompts) dans un fichier `.zip`.

**Trois fournisseurs, un geste pour changer**
- Une clé **Fireworks** (facturation à l'usage), **Featherless** (abonnement forfaitaire) et/ou **NanoGPT** (abonnement ou
  paiement à l'usage).
- **Un seul champ** pour coller une clé : l'app reconnaît le service toute seule. « Ajouter une clé » pour en avoir plusieurs.
- Avec plusieurs clés, le service actif se change d'un geste, dans les Réglages ou en haut du sélecteur de modèle :
  la liste, le modèle par défaut et les nouveaux chats suivent. Un chat garde son fournisseur : tu peux rouvrir un chat
  Featherless quand Fireworks est actif.
- Featherless : ~7 500 modèles recherchables, badge « vision », modèles **verrouillés** (HuggingFace) ou **hors de ton plan**
  signalés, coût de **concurrence** (⚡×N), contexte effectif borné par ton plan, plan affiché dans les Réglages.
- NanoGPT : ~600 modèles, modèles de ton abonnement marqués **Inclus** et classés en premier, modèles **hors abonnement**
  signalés, quota de la semaine et solde dans les Réglages.

**Modèles et prompts**
- Filtre **non censurés / standard** (indicatif, d'après les noms) et fiche complète d'un modèle par appui long.
- Liste des modèles rechargée au démarrage et à chaque erreur liée aux modèles ; **modèle par défaut** pour chaque nouveau chat.
- **Prompts système illimités**, un par défaut ; choisis au début d'une discussion puis **figés** : un chat
  garde pour toujours le prompt avec lequel il a démarré (ou l'absence de prompt).
- Un [guide de rédaction](docs/GUIDE_PROMPTS_SYSTEME.md) par famille de modèles (GLM, DeepSeek, Qwen, Kimi,
  MiniMax, gpt-oss, Nemotron) et des modèles de départ.

**Lecture**
- Réponses **en streaming**, markdown rendu de façon transparente (aucune boîte « markdown »), très gros textes fluides.
- **Raisonnement** (thinking) streamé dans un bloc repliable : aperçu fixe des 5 premières lignes, « Tout afficher »
  pour tout lire, re-toucher le ☰ pour replier.
- Auto-scroll intelligent : suit le texte quand tu es en bas, te laisse libre dès que tu remontes.
- Interface edge-to-edge qui respecte la barre de navigation (3 boutons ou gestes) et le clavier.

**Paramètres de génération**
- Température, tokens max, mots d'arrêt, top-p/top-k/min-p, pénalités, seed, effort de raisonnement,
  accessibles **directement depuis le chat**. Ils sont **globaux** : identiques dans toutes les conversations,
  quel que soit le modèle, et conservés quand tu fermes l'app.

**Coûts**
- Fireworks : icônes **`$` à `$$$$`** à côté de chaque modèle (indicatif, table de prix datée) et carte « Compte Fireworks »
  dans les Réglages (dépenses du mois lues sur ton compte, crédit estimé à partir du solde que tu saisis).
- NanoGPT : mêmes icônes, calculées sur les prix de son API ; « Inclus » remplace le `$` si ton abonnement couvre le modèle.
- Featherless : pas de prix par token (abonnement forfaitaire), donc pas de `$` ni de carte de dépenses.

## Installer

1. Depuis ton téléphone, ouvre la [release `latest`](https://github.com/17h59/fireworks/releases/tag/latest)
   et télécharge `fw-chat.apk` (autorise l'installation depuis ce navigateur si Android le demande).
2. Au premier lancement, colle ta **clé API** (créée sur
   [fireworks.ai](https://fireworks.ai), [featherless.ai](https://featherless.ai) ou [nano-gpt.com](https://nano-gpt.com)). Elle est stockée **chiffrée**
   via l'Android Keystore. Tu pourras ajouter d'autres clés dans les Réglages.
3. Choisis un modèle, écris, c'est parti.

L'APK est reconstruit automatiquement à chaque push sur `main` : la release `latest` est toujours à jour, et
chaque version s'installe par-dessus la précédente sans perdre tes données.

## Documentation

| Document | Contenu |
|---|---|
| [Guide d'utilisation](docs/UTILISATION.md) | Prise en main, branches, prompts, réglages, coûts, sauvegarde |
| [Guide des prompts système](docs/GUIDE_PROMPTS_SYSTEME.md) | Comment rédiger un prompt système selon la famille de modèle |
| [Développement](docs/DEVELOPPEMENT.md) | Builder, tester, CI, conventions |
| [Architecture](docs/ARCHITECTURE.md) | Couches, sémantique des branches, API Fireworks |
| [API markdown](docs/MARKDOWN_API.md) | Le parseur incrémental et le rendu Compose |

## Confidentialité et sécurité

- Aucune télémétrie. Aucun serveur tiers, sauf si tu actives la **recherche web** : les mots recherchés (choisis par l'IA à
  partir de la discussion) et l'adresse des pages lues passent alors par [Exa](https://exa.ai). La conversation ne lui est
  jamais envoyée. L'IA ne peut lire que des pages issues d'une recherche ou dont tu as écrit l'adresse.
- Permissions : `INTERNET`, plus un service de premier plan et les
  notifications pour que les réponses longues continuent quand tu changes d'application.
- Clé API chiffrée (AES-256/GCM, Android Keystore), exclue des sauvegardes Android (`allowBackup=false`).
- HTTPS uniquement. L'APK est signé avec une clé de debug **publique** versionnée dans le dépôt (pour que les mises à jour
  s'installent sans configuration) : ne distribue pas cet APK comme un binaire « de confiance ».

## Licence

Voir [LICENSE](LICENSE).
