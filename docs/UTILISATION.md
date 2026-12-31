# Guide d'utilisation

## Premier lancement

Colle ta clé API et valide. L'app reconnaît le service (Fireworks, Featherless ou NanoGPT) au format de la clé, charge
ses modèles et choisit un modèle par défaut (modifiable dans **Réglages**). Tu arrives sur un **nouveau chat** vide.
Voir [Clés et services](#clés-et-services) pour en utiliser plusieurs.

## Écrire un message

- En haut du chat, deux pastilles : le **modèle** (avec son coût `$`) et le **prompt système**. Tu peux les
  changer **tant que tu n'as pas envoyé le premier message**.
- Une fois le premier message envoyé, le prompt système est **verrouillé** (🔒) : toucher la pastille affiche le
  texte figé. Le modèle reste modifiable à tout moment.
- Le bouton d'envoi devient **■** pendant la génération : il l'arrête en conservant le texte déjà reçu.
- La génération continue si tu quittes l'app, `/btw` compris (une notification discrète « Réponse en cours… » s'affiche).
  Si elle se coupe quand même, touche **Réglages > Réponses en arrière-plan** : l'économie de batterie de certains téléphones
  arrête les apps. Ne ferme pas l'app depuis la liste des apps récentes pendant une réponse.

## Poser une question à part (/btw)

Écris `/btw` suivi de ta question (ou tape `/` puis touche la suggestion) : une feuille s'ouvre par-dessus le chat et l'IA y
répond en connaissant toute la conversation. `/btw` seul ouvre la feuille vide.

- **Rien n'est ajouté au chat** : ni ta question, ni la réponse. Tout disparaît quand tu fermes la feuille.
- Tu peux poser plusieurs questions à la suite, et même en poser une pendant que l'IA répond dans le chat.
- Dans une histoire ou un jeu de rôle, l'IA répond hors personnage, sans faire avancer le récit.
- **Copier** ou **Insérer dans le message** récupère la réponse. Ton brouillon et ses images restent en place.
- Une question à part consomme des tokens comme un message normal.

### Faire corriger la conversation

Demande un changement dans `/btw`, et l'IA modifie elle-même les messages déjà écrits, les siens comme les tiens, sans rien
régénérer : « ce personnage ne doit pas fumer, enlève-le partout », « la chronologie n'est pas claire, corrige-la ».

- Elle parcourt toute la conversation, y compris le début compacté et son résumé, puis relit ses changements. Compte de quelques
  secondes à une minute ou deux, et davantage de tokens qu'une question.
- Tout s'enregistre d'un coup, à la fin. Si tu arrêtes, si tu fermes la feuille ou en cas d'erreur, rien n'est modifié.
- La carte de résultat dit combien de messages ont changé. **Voir** montre l'ancien texte barré et le nouveau surligné ;
  touche le titre d'un message pour y aller. **Annuler** remet tout, **Rétablir** un seul message.
- Plus tard, menu **⋮ › Annuler les modifications de /btw** : les 20 dernières demandes du chat y restent, même après avoir
  quitté l'app.
- Si un message a encore changé depuis, il n'est pas écrasé : l'app te le dit et propose **Rétablir quand même**.
- Pendant une réponse dans le chat, les changements attendent qu'elle soit finie. Cette réponse-là n'est pas modifiée.
- Seule la branche affichée est modifiée. Les images, les réflexions et les sources ne changent jamais.
- Relis le résultat : un petit modèle peut oublier une allusion ou écrire une phrase maladroite. Sur une très longue conversation,
  l'app te prévient si tout n'a pas été relu.
- L'historique d'annulation ne suit ni les copies de chat (fork) ni les sauvegardes ; les textes corrigés, si.

## Chercher sur le web

Le **globe** à gauche du champ active la recherche web, pour tous les chats, jusqu'à ce que tu le désactives. Il s'efface, comme le bouton
image, pendant que tu écris ; ferme le clavier pour les retrouver.

- L'IA décide elle-même quand chercher et quelles pages lire (six appels au plus par réponse). L'avancement s'affiche dans la
  réponse : « Recherche : … », « Lecture : … ». **■** arrête tout et garde le texte déjà écrit.
- Sous la réponse, **N sources** se déplie : mots recherchés et pages trouvées, à toucher pour les ouvrir.
- Pour faire lire une page précise, colle son adresse dans ton message.
- Certains modèles ne savent pas se servir d'outils : l'app fait alors une seule recherche avant la réponse.
- Les mots recherchés et les adresses lues passent par Exa (exa.ai), un service externe gratuit et sans compte. S'il est
  saturé, l'IA te le dit : réessaie un peu plus tard. Chaque recherche consomme aussi des tokens chez ton service d'IA.

## Suivre et compacter le contexte

Sous chaque réponse, **↑** indique les tokens lus par l'IA et **↓** ceux qu'elle a écrits. La jauge au-dessus du champ montre
la place prise dans le contexte du modèle ; « ~ » signale une estimation. Touche-la pour ouvrir le détail et compacter.

- **Compacter** : le début du chat est résumé, et les derniers échanges restent mot pour mot. Rien n'est effacé : tu gardes tous
  tes messages à l'écran, seul ce qui est envoyé à l'IA change.
- **Histoire** ou **Discussion** : l'app choisit, tu peux changer. Le mode Histoire garde la trame, les personnages, les
  détails à respecter et le style d'écriture.
- Un repère dans le chat marque la limite. Touche-le pour lire le résumé, le corriger, le refaire ou l'annuler.
- **Au plafond**, l'app compacte toujours toute seule. **Compactage automatique** (désactivé par défaut) le fait plus tôt.
- Chaque branche a son propre résumé. Le résumé est écrit par le modèle du chat et consomme donc des tokens.

## Envoyer des images

Le bouton image apparaît à gauche du champ quand le modèle du chat lit les images (repère-le dans le sélecteur de modèle).

- **Photos** ouvre la galerie : les images partent dans l'ordre où tu les coches. **Fichiers** ouvre tes dossiers : elles
  sont rangées par nom, page 2 avant page 10. Tu peux ajouter plusieurs lots à la suite, jusqu'à **50 images par message**.
- Les vignettes sont numérotées dans l'ordre d'envoi. ✕ en retire une, **Tout retirer** les enlève toutes. Le texte est
  facultatif.
- Touche une image envoyée pour l'ouvrir en plein écran : balaie pour changer de page, pince ou touche deux fois pour zoomer.
- Une image trop grande est réduite, et une bande très haute (webtoon) est découpée en plusieurs images, de haut en bas. La
  position GPS et les autres métadonnées sont retirées.
- **Les images repartent à chaque message** : compte environ 2 000 tokens par page, à chaque tour. Pour un long résumé, un
  nouveau chat par chapitre coûte moins cher.
- Si l'envoi est trop lourd pour le service, l'app allège les copies envoyées, puis laisse de côté les plus anciennes images
  de la conversation, et te le dit au-dessus du champ.
- Le message « Environ … tokens pour un contexte de … » est une estimation : tu peux quand même envoyer. Sur Featherless, un
  contexte de 32k ne suffit pas pour 30 pages.
- **Modèle sans images** : les images que tu prépares restent là, mais l'envoi attend que tu changes de modèle ou que tu les
  retires. Celles déjà dans le chat ne lui sont pas transmises.

## Sélectionner du texte

Appuie longuement sur un mot, dans n'importe quel message, une réflexion dépliée ou une réponse `/btw`. Étire les poignées à
travers les paragraphes, les listes, les tableaux et le code, puis copie, partage ou traduis avec la barre d'Android.

- Une poignée tirée au-delà du haut ou du bas de la liste la fait défiler. La sélection reste quand tu fais défiler toi-même.
- Touche ailleurs ou fais retour pour l'effacer.
- Pendant une réponse, l'affichage du texte attend tant que tu sélectionnes, puis rattrape son retard. Rien n'est perdu.
- Pour prendre un message très long d'un coup : ⋮ → **Sélectionner le texte** l'ouvre en plein écran, avec **Tout copier**.

## Le raisonnement

Les modèles à raisonnement affichent leur réflexion dans un bloc **☰ Réflexion** au-dessus de la réponse :
aperçu des 5 premières lignes, **Tout afficher** pour tout lire, toucher le ☰ pour replier. Le bloc se replie
tout seul quand la réponse commence.

Les modèles à raisonnement dépensent des tokens pour réfléchir : si une réponse est coupée (« Réponse tronquée »),
augmente **Tokens max** dans ⚙.

## Modifier, brancher, forker

| Action | Effet |
|---|---|
| ✏️ sur un de tes messages → **Envoyer et régénérer** | Crée une **branche** : l'IA répond à la nouvelle version. |
| ✏️ → **Enregistrer** | Modifie le texte sur place. Pas de branche, pas de régénération. |
| ✏️ sur une réponse de l'IA → **Enregistrer** | Corrige la réponse sur place. |
| ↻ sur une réponse | Génère une réponse alternative (nouvelle branche). |
| `‹ 2/3 ›` | Passe d'une branche à l'autre ; le reste de la conversation suit la branche choisie. |
| ⋮ → **Nouveau chat à partir d'ici** | Copie la conversation jusqu'à ce message dans un nouveau chat « Fork de … ». |
| ⋮ → **Supprimer le message** | Supprime le message **et tout ce qui le suit**. |

## Tiroir : chats, recherche, prompts

Ouvre le tiroir avec ☰ (ou en glissant depuis le bord) : **Nouveau chat**, recherche par nom (insensible à la
casse et aux accents), liste groupée par date. ⋮ sur un chat : renommer, dupliquer, supprimer. En bas :
**Prompts système** et **Réglages**.

## Prompts système

**Prompts système** : crée autant de prompts que tu veux (nom, famille facultative, texte). L'étoile ⭐ définit le
prompt **par défaut** (ou « Aucun prompt système »). L'éditeur propose des modèles de départ par famille et des
conseils ; `{{date}}`, `{{heure}}` et `{{date_iso}}` sont remplacés à la création d'un chat. Modifier un prompt
n'affecte jamais les chats déjà créés. Voir le [guide de rédaction](GUIDE_PROMPTS_SYSTEME.md).

## Paramètres de génération (⚙)

Ouverts depuis ⚙ dans un chat ou depuis les Réglages. Un seul jeu de paramètres pour **toutes** les conversations : température, tokens max, raisonnement, mots d'arrêt,
top-p / top-k / min-p, pénalités, seed. Chaque paramètre peut rester sur « Défaut du modèle » (non envoyé). Les
changements sont enregistrés automatiquement. Le raisonnement « Aucun » est ignoré pour les modèles qui le refusent
(GLM, gpt-oss).

## Clés et services

FW Chat parle à trois services : **Fireworks**, **Featherless** et **NanoGPT**. Le service **actif** fournit la liste des
modèles et le modèle par défaut des nouveaux chats.

- **Ajouter une clé** : Réglages → **Ajouter une clé**, colle-la, valide. L'app vérifie qu'elle fonctionne ; si elle est
  refusée, rien n'est enregistré. Le service ajouté devient actif. S'il avait déjà une clé, l'app te prévient avant de la
  remplacer.
- **Service non reconnu** : si le format de la clé est inconnu (par exemple une ancienne clé NanoGPT), l'app te demande de
  choisir le service. Elle n'essaie **jamais** ta clé auprès de plusieurs services.
- **Remplacer ou supprimer** : touche une clé enregistrée. L'ancienne est conservée si la nouvelle est refusée. Supprimer
  la clé du service actif bascule sur un autre service qui a une clé ; sans aucune clé, tu reviens à l'écran d'accueil.
- **Changer de service** : avec au moins deux clés, un sélecteur apparaît dans les Réglages et en haut du sélecteur de
  modèle. Dans un nouveau chat, le modèle passe tout de suite au modèle par défaut du service choisi.
- **Chats existants** : un chat reste lié à son fournisseur (déduit de son modèle). Un chat Featherless s'ouvre et se
  poursuit normalement même si Fireworks est actif (la pastille affiche alors « Featherless » discrètement).
- **Modèles Featherless** (~7 500) : la recherche porte sur l'organisation et le nom, et la liste n'affiche que les
  200 premiers résultats (« Affine ta recherche… »). Les modèles disponibles sur ton plan viennent d'abord.
  - **Verrouillé** (cadenas) : le modèle exige de connecter ton compte HuggingFace sur featherless.ai. Tu peux le
    sélectionner, mais l'envoi sera refusé tant que ce n'est pas fait (bouton « Ouvrir featherless.ai » dans l'erreur).
  - **Hors de ton plan** (ligne grisée) : le modèle n'est pas inclus dans ton abonnement.
  - **⚡×N** : coût de **concurrence**. Ton plan offre un nombre d'unités simultanées (4 sur le plan de test) ; un gros
    modèle en consomme plusieurs, donc moins de réponses en parallèle. Si la limite est atteinte, attends la fin d'une
    autre réponse puis **Réessayer**.
  - **Contexte** : le contexte effectif est le plus petit entre celui du modèle et celui de ton plan (32k sur le plan de test).
  - Un modèle « froid » peut mettre plusieurs minutes à charger : réessaie plus tard ou choisis-en un autre.
- **Raisonnement** : sur Featherless, seul le niveau **Aucun** agit (désactive la réflexion si le modèle le permet) ; les
  autres niveaux n'ont pas d'effet.
- **Compte Featherless** : quand Featherless est actif, Réglages affiche le nom du plan, la concurrence et le contexte
  max. C'est un abonnement forfaitaire : **aucun coût en dollars** n'est affiché (ni `$`, ni dépenses, ni crédit).

- **Modèles NanoGPT** (~600) :
  - **Inclus** : couvert par ton abonnement actif. Ces modèles viennent en premier et le modèle par défaut en fait partie.
  - **Hors abonnement** (ligne grisée) : ta clé n'a pas le droit de payer à l'usage, l'envoi sera refusé.
  - **Raisonnement** : si le modèle n'a pas le niveau choisi, l'app utilise le plus proche et te le dit dans ⚙.
- **Compte NanoGPT** : quand NanoGPT est actif, Réglages affiche ton quota de tokens (utilisé, restant, date de remise à zéro)
  puis ton solde.

## Trouver un modèle

- **Filtre** sous la recherche : **Tous**, **Non censurés** ou **Standard**. Il se combine avec la recherche et reste
  mémorisé. Il est **indicatif** : les services ne disent pas en général si un modèle est censuré. L'app se fie à la
  catégorie donnée par NanoGPT et, ailleurs, aux noms (« uncensored », « abliterated », « heretic », « dolphin »…). Un
  modèle peu censuré sans nom parlant reste donc dans **Standard**.
- **Appui long** sur un modèle : sa fiche, avec le nom et l'identifiant complets (copiable), le service, le contexte, le coût.

## Coûts (Fireworks et NanoGPT)

- `$` → `$$$$` à côté des modèles : coût relatif d'utilisation, d'après les prix publics de Fireworks
  (table datée, **indicative**) ou ceux que donne l'API de NanoGPT. Pas d'icône = prix inconnu.
- **Réglages → Compte Fireworks** : dépenses du mois lues sur ton compte, rafraîchies à l'ouverture des Réglages et à
  la fin de chaque réponse (Fireworks peut les facturer avec jusqu'à un jour de retard).
  Fireworks n'expose pas le solde par API : saisis **une fois** ton solde (visible sur app.fireworks.ai/billing) et
  l'app affiche un **crédit estimé** = solde saisi − dépenses depuis.

## Sauvegarde

**Réglages → Sauvegarde** : exporte un fichier `.zip` (chats, branches, images, prompts) ou importe-en un
(**Fusionner** ou **Remplacer tout**). Les anciennes sauvegardes `.json` s'importent toujours. La clé API n'est pas incluse. Tout est stocké uniquement sur ton téléphone :
exporte de temps en temps.

## Dépannage

| Symptôme | Piste |
|---|---|
| « Clé API invalide » | Réglages → touche la clé pour la remplacer. |
| Modèle « introuvable / non déployé » | Recharge la liste (sélecteur de modèle ↻) ou choisis un autre modèle : certains modèles listés ne sont pas servis. |
| Réponse vide ou coupée | Augmente **Tokens max** ; les modèles à raisonnement en consomment beaucoup. |
| « Envoi trop volumineux » | Envoie les images en plusieurs fois, ou continue dans un nouveau chat. |
| Erreur 429 | Trop de requêtes rapprochées : patiente quelques secondes (l'app réessaie seule au début d'une requête). |
| Crédit estimé faux | Ressaisis ton solde actuel (Réglages → Compte Fireworks). |
