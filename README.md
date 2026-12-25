# gws-community-server

Serveur communautaire pour **Greenwood School +** — totalement séparé de
l'API Boti de l'école. Il héberge les contributions des parents et élèves :

- **Devoirs suggérés** — un parent propose un devoir (matière, contenu,
  date de remise) ; les autres parents le voient et votent.
- **Signalements d'emploi du temps** — signaler un problème (cours manquant,
  salle erronée…), visible par tous les parents.
- **Corrections d'emploi du temps** — proposer une correction rattachée à un
  signalement.
- **Signalements d'abus** — signaler un contenu (devoir, problème, correction)
  pour qu'un modérateur le retire.
- **Événements communautaires** — réunions, sorties, conseils de classe…
  liste **publique** (comme les devoirs) filtrable par catégorie et par date.
- **Classification IA côté serveur** — `POST /ia/classer` reçoit des contenus
  bruts et renvoie les décisions finales (type/catégorie, confiance, origine,
  date) : Jev via OpenCode Go (clé `OPENCODE_API_KEY` du serveur), seuil de
  confiance, heuristique de repli, dates et cache vivent ici. L'ancien relais
  `POST /ia/decisions` reste disponible pour compatibilité.

## Authentification : jeton de mots

Aucun compte, aucun mot de passe, aucune donnée personnelle. À la première
utilisation, le client appelle :

```
POST /compte   →   {"jeton":"eagle-smell-bootlace-hypnoses-saddlebag-bunkhouse",
                    "mentionsVersion":"2026-09-27"}
```

`mentionsVersion` est la date de la notice à présenter avant la première
écriture (voir **Mentions** plus bas) : un client qui garde la notice en
local la compare à celle-ci pour savoir si sa copie est périmée.

Le jeton — six mots tirés d'une liste de 243, soit ≈ 2×10¹⁴ combinaisons —
sert à la fois d'identité et d'identifiant d'affichage. Chaque requête
d'écriture le passe en en-tête :

```
Authorization: Bearer eagle-smell-bootlace-hypnoses-saddlebag-bunkhouse
```

Le serveur ne reçoit jamais de nom ; les lectures sont publiques.

Les jetons d'auteur ne figurent jamais dans une réponse : `GET /devoirs`,
`GET /edt/problemes`, `GET /edt/corrections`, `GET /evenements`, `POST /devoirs`,
`POST /devoirs/{id}/vote` et `POST /evenements` renvoient leurs contenus sans champ `auteur`, ce
qui empêche d'identifier (ou de deviner) un compte à partir des listes
publiques. À la place, chaque contenu porte **`auteurId`** : un identifiant
pseudonyme stable, obtenu par empreinte tronquée du jeton, qui permet de
reconnaître les contributions d'un même compte — les signatures « même auteur »
— sans jamais exposer le jeton lui-même. Un même compte a toujours le même
`auteurId`, sur toutes les listes.

Toute écriture n'accepte que deux jetons : un jeton délivré par `POST /compte`
(ou le jeton de modération). Un jeton révoqué ou inconnu reçoit `401`.

## Suppression et modération

La suppression est **physique** : la ligne quitte la base, ses votes et ses
signalements compris.

- `DELETE /devoirs/{id}`, `DELETE /edt/problemes/{id}`,
  `DELETE /edt/corrections/{id}`, `DELETE /evenements/{id}` — réservés à
  **l'auteur du jeton**, ou au jeton de modération (`GWS_ADMIN_TOKEN`) qui
  supprime n'importe quel contenu.
- `DELETE /compte` — **révoque le jeton** : il ne peut plus rien écrire (ni se
  supprimer de nouveau). Le contenu qu'il a publié reste en place, à la charge
  de la modération s'il est indésirable.
- `POST /signalements` — signale un contenu abusif (`cible` vaut `devoir`,
  `probleme` ou `correction`) ; `GET /signalements` les liste sans le jeton du
  signalant. Supprimer la cible purge ses signalements.

Réponses : `204 No Content` si la suppression a réussi, `404` si la cible
n'existe pas, `403` si vous n'êtes ni l'auteur ni la modération, `401` si le
jeton est absent, inconnu ou révoqué, `409` si le contenu est déjà signalé.

## Votes

- Un vote est enregistré par couple `(devoirId, jeton)` : **un jeton ne
  compte qu'une fois par devoir**.
- Un second vote du même jeton **remplace** le précédent (+1 → −1 → +1),
  il ne se cumule jamais.
- On ne vote pas pour sa propre suggestion : `403 Forbidden`.
- `vote` n'accepte que `+1` ou `−1`, sinon `400 Bad Request`.

## CORS

Un client embarqué dans une autre origine (application parente, portail
élève, page statique hébergée ailleurs) appelle le serveur depuis un
navigateur : le plugin `ktor-server-cors` répond aux pré-vols `OPTIONS` et
pose les en-têtes attendus.

- **Origines** : la liste `GWS_ORIGINS`, séparées par des virgules ou des
  espaces (ex. `https://parent.greenwood.example,https://portail.example`).
  **Sans cette variable, aucune origine n'est admise** : une origine non
  listée reçoit `403 Forbidden`.
- **Méthodes** : `GET`, `POST`, `DELETE` — les trois familles de l'API.
- **En-têtes** : `Authorization` (le jeton) et `Content-Type`
  (`application/json`).
- **Pas de cookies** : `allowCredentials = false`, l'authentification reste
  portée par le jeton `Authorization`.

Un pré-vol abouti répond `200 OK` avec `Access-Control-Allow-Origin`,
`Access-Control-Allow-Methods`, `Access-Control-Allow-Headers` et
`Access-Control-Max-Age` (Ktor ne renvoie jamais `204` sur ce point).

## Tri, filtres et pagination

Les trois listes publiques se lisent avec des paramètres d'URL (facultatifs,
valeurs sans accent acceptées : `matiere` = `matière`, `recent` = `récent`).
Une valeur mal formée répond `400 Bad Request` — jamais une page vide prise
pour un résultat.

| Paramètre | Routes | Effet |
|---|---|---|
| `tri=votes\|récent` | `/devoirs` | **`votes` par défaut** : votes décroissants, puis `crééÀ` décroissants ; `récent` : `crééÀ` décroissant |
| `matière=…` | `/devoirs` | filtre exact sur la matière, casse et accents ignorés |
| `date=AAAA-MM-JJ` | `/edt/problemes`, `/edt/corrections`, `/evenements` | filtre exact sur la date concernée |
| `categorie=…` | `/evenements` | filtre exact sur la catégorie, casse et accents ignorés (`Réunion` = `reunion`) |
| `etat=ouvert\|résolu` | `/edt/problemes` | `résolu` = au moins une correction rattachée au signalement (état déduit, jamais stocké) |
| `problèmeId=…` | `/edt/corrections` | ne renvoie que les corrections d'un signalement |
| `depuis=<époque>` | `/devoirs`, `/edt/problemes`, `/edt/corrections`, `/evenements` | ne renvoie que les nouveautés ; millisecondes, ou secondes si la valeur est plus petite que 10¹¹ |
| `limite=…&offset=…` | `/devoirs`, `/edt/problemes`, `/edt/corrections`, `/evenements` | pagination, `limite` par défaut **50** (maximum 500), `offset` à 0 |

Chaque réponse porte l'en-tête **`X-Total-Count`** : nombre d'éléments après
filtres mais **avant** pagination — de quoi afficher « 12 résultats, page 1
sur 1 » sans rappeler la liste. Les listes sont toujours triées, jamais dans
l'ordre d'insertion brut : les votes ont donc un effet visible sur
l'affichage.

`GET /evenements` est une **liste publique** comme les autres (aucun jeton
requis) : elle est triée par **date croissante** puis par identifiant — l'ordre
du calendrier — et chaque entrée porte `id`, `auteurId`, `titre`,
`description`, `categorie`, `date` et `creeA`, jamais le jeton de l'auteur.

```
GET /devoirs?tri=votes&matière=SVT&limite=20&offset=0
GET /devoirs?depuis=1790000000000        → uniquement les nouveautés
GET /edt/problemes?date=2026-09-28&etat=ouvert
GET /edt/corrections?problèmeId=42
GET /evenements?categorie=Réunion&date=2027-01-15
```

## Événements communautaires

`POST /evenements` (jeton requis, même authentification que `POST /devoirs`)
publie un événement :

```json
{"titre":"Réunion parents-professeurs","description":"Salle polyvalente",
 "categorie":"Réunion","date":"2027-01-15"}
```

- `titre` obligatoire (≤ 120 caractères), `date` obligatoire au format
  `AAAA-MM-JJ` (date réelle : `2027-02-30` est refusé) ;
- `description` facultative (≤ 1000 caractères, vide par défaut),
  `categorie` facultative (≤ 40 caractères, **`Autre`** par défaut) ;
- `400` si un champ est invalide, `413` si le corps dépasse **10 Ko** ;
- réponse `201` : l'objet public de l'événement.

`DELETE /evenements/{id}` est réservé à l'auteur ou à la modération.

## Classification IA côté serveur : `POST /ia/classer`

Route **publique** (aucun jeton utilisateur), corps limité à **256 Ko** et
**300 éléments**. L'app envoie des contenus bruts :

```json
{"devoirs":[{"id":"o:42","titre":"DS n°3","description":"…","matiere":"Mathématiques"}],
 "evenements":[{"id":"a:17","titre":"Réunion parents","description":"…","date":null}]}
```

et reçoit les décisions finales :

```json
{"devoirs":[{"id":"o:42","type":"Examen","confiance":0.91,"origine":"Jev"}],
 "evenements":[{"id":"a:17","categorie":"Réunion","confiance":0.9,"date":"2027-01-15","origine":"Jev"}]}
```

Le serveur appelle OpenCode Go (Jev / System One, modèle `jev-1.14`,
surchargeable avec `OPENCODE_JEV_MODEL`) avec sa clé `OPENCODE_API_KEY`. Si
la réponse est valide et que sa confiance atteint **0,75**, elle est retenue
(`origine: "Jev"`). Sinon — ou sans clé / en cas d'erreur upstream — le
serveur applique son heuristique déterministe (`origine: "Heuristique"`) et
extrait les dates. Les appels Jev sont parallélisés (six au plus) et les
décisions sont mises en cache en mémoire (deux mille entrées). Un corps
invalide, un `id`/`titre` vide ou plus de 300 éléments répondent `400`.

La clé se règle dans `/etc/gws/gws.env` sur le serveur :

```bash
echo 'OPENCODE_API_KEY=oc_sk_...' >> /etc/gws/gws.env
systemctl restart gws-community-server
```

## Ancien relais de décisions JEV : `POST /ia/decisions`

Route **publique** (aucun jeton utilisateur), conservée pour compatibilité.
Par défaut, le serveur appelle OpenCode Go :
`https://opencode.ai/inference/go/systemone/v1/systemone` (modèle
`jev-1.14`, surchargeable avec `OPENCODE_JEV_MODEL`). Le corps est
`{"state":…,"question":…,"choices":[…]}` et la réponse
`{"label":…,"confidence":…,"probabilities":{…}}`.

Sans `OPENCODE_API_KEY`, le serveur peut encore relayer le corps Jev brut vers
`https://iajev.com/api/v1/decisions/run` avec `JEV_API_KEY` ; sans aucune des
deux clés, la route répond `503` avec
`{"erreur":"OPENCODE_API_KEY non configurée"}`. Le corps est limité à **10 Ko**
(`413` au-delà). Une erreur upstream est traduite en `502`, sans jamais
exposer la clé.

## Mentions

`GET /mentions` (publique, sans jeton) renvoie la notice d'information et de
confidentialité, à afficher avant la première écriture :

```json
{
  "version": "2026-09-27",
  "sections": [
    {"id":"editeur","titre":"Éditeur","texte":"…"},
    {"id":"donnees","titre":"Données collectées","texte":"…"},
    {"id":"usage","titre":"Règles d'usage","texte":"…"},
    {"id":"moderation","titre":"Modération et suppression","texte":"…"},
    {"id":"droits","titre":"Vos droits","texte":"…"}
  ]
}
```

- La notice est **servie par le serveur** : tous les clients affichent la
  même version, sans duplication du texte.
- `version` suit le format `AAAA-MM-JJ` et **ne change que si le texte
  change** ; `POST /compte` renvoie la même valeur dans `mentionsVersion`,
  ce qui permet d'invalider une copie locale. Si l'utilisateur refuse, le
  client peut appeler `DELETE /compte` — le jeton est révoqué.
- Aucun nom ni adresse n'est inventé : le contact de la section « Éditeur »
  provient de la variable `GWS_CONTACT`, et la section le mentionne
  uniquement si elle est définie.

## API

| Méthode | Chemin | Auth | Corps |
|---|---|---|---|
| POST | `/compte` | — | — (→ `jeton`, `mentionsVersion`) |
| DELETE | `/compte` | jeton | — (révocation définitive) |
| GET | `/health` | — | — |
| GET | `/mentions` | — | — (notice, cinq sections) |
| GET | `/devoirs` | — | — (`?tri`, `?matière`, `?depuis`, `?limite`, `?offset`, `X-Total-Count`, sans `auteur`) |
| POST | `/devoirs` | jeton | `{"matière","contenu","dateRemise"?}` |
| DELETE | `/devoirs/{id}` | auteur ou modération | — |
| POST | `/devoirs/{id}/vote` | jeton | `{"vote":1 ou -1}` (un vote par jeton, remplace le précédent, pas pour soi-même) |
| GET | `/edt/problemes` | — | — (`?date`, `?etat`, `?depuis`, `?limite`, `?offset`, `X-Total-Count`, sans `auteur`) |
| POST | `/edt/problemes` | jeton | `{"description","date"}` |
| DELETE | `/edt/problemes/{id}` | auteur ou modération | — |
| GET | `/edt/corrections` | — | — (`?problèmeId`, `?date`, `?depuis`, `?limite`, `?offset`, `X-Total-Count`, sans `auteur`) |
| POST | `/edt/corrections` | jeton | `{"problèmeId"?,"description","date"}` |
| DELETE | `/edt/corrections/{id}` | auteur ou modération | — |
| GET | `/signalements` | — | — (sans `auteur`) |
| POST | `/signalements` | jeton | `{"cible","cibleId","raison"}` |
| GET | `/evenements` | — | — (`?categorie`, `?date`, `?depuis`, `?limite`, `?offset`, `X-Total-Count`, sans `auteur` ; tri date croissante puis id) |
| POST | `/evenements` | jeton | `{"titre","description"?,"categorie"?,"date"}` (`categorie` défaut `Autre`, `titre` ≤ 120, `description` ≤ 1000, `date` AAAA-MM-JJ) |
| DELETE | `/evenements/{id}` | auteur ou modération | — |
| POST | `/ia/decisions` | — (clé `OPENCODE_API_KEY` côté serveur) | relais Jev brut historique (≤ 10 Ko ; `503` sans clé, `502` si l'upstream échoue) |
| POST | `/ia/classer` | — (clé `OPENCODE_API_KEY` côté serveur) | classification IA serveur (Jev puis heuristique, dates, cache ; ≤ 256 Ko, 300 éléments) |

## Stockage : base SQLite

Les données vivent dans une **base SQLite embarquée** (`org.xerial:sqlite-jdbc`)
à côté du serveur : aucun service externe, le fichier unique convient au
déploiement VPS / systemd décrit plus bas.

- **WAL** (`PRAGMA journal_mode=WAL`) : les lectures ne bloquent plus pendant
  une écriture, et une écriture touche la ligne concernée au lieu de réécrire
  tout l'état — c'était le coût appliqué à chaque `POST` auparavant.
- **Écritures transactionnelles** : un vote (ligne *et* total), une suppression
  (contenu, votes *et* signalements), une inscription vont ensemble ou pas du
  tout ; un arrêt au mauvais moment ne corrompt rien.
- **Requêtes SQL** : filtres, tri et pagination des listes publiques sont
  exécutés par SQLite (`LIMIT`/`OFFSET`), l'historique n'a donc pas à tenir en
  mémoire.
- **Migration** : à la première ouverture, un ancien fichier JSON
  (`data/communaute.json`) est importé dans la base, puis déplacé dans
  `data/archives/`. Un fichier illisible est journalisé en erreur (`Migration
  impossible : …`) et **laissé en place** : jamais de perte silencieuse.
- **Tables** : `comptes`, `devoirs`, `votes` (clé composée
  `devoir_id, jeton` — un vote par jeton et par devoir), `problemes`,
  `corrections`, `signalements`, `evenements` (`id`, `auteur`, `titre`,
  `description`, `categorie`, `categorie_norm`, `date`, `cree_a`).

## Lancer

```bash
./gradlew run          # écoute sur :8080, base data/communaute.db
./gradlew test         # suite de tests
```

Variables d'environnement : `PORT` (défaut 8080), `GWS_DATA`
(chemin du stockage, défaut `data/communaute.db` ; on peut y laisser
l'ancien `data/communaute.json`, qui est alors importé à la première
ouverture puis archivé),
`GWS_ADMIN_TOKEN` (jeton de modération autorisé à supprimer n'importe quel
contenu ; sans cette variable, aucun jeton n'a ce droit),
`GWS_ORIGINS` (origines autorisées à appeler le serveur depuis un navigateur,
voir **CORS** ; sans cette variable, aucune origine externe n'est admise),
`GWS_CONTACT` (contact affiché dans la section « Éditeur » des `GET /mentions`
— recommandé en production, faute de quoi la notice ne donne aucun moyen de
contact),
`OPENCODE_API_KEY` (clé OpenCode Go utilisée par la classification serveur
`POST /ia/classer` et le relais historique ; le relais `/ia/decisions` répond
`503` sans clé, `/ia/classer` retombe sur l'heuristique), et facultativement
`OPENCODE_JEV_MODEL` (défaut `jev-1.14`). `JEV_API_KEY` reste acceptée pour
l'ancien relais `iajev.com`.

## Déploiement

`./gradlew installDist` produit `build/install/gws-community-server/` avec
les scripts `bin/gws-community-server` prêts pour un VPS ou une unité
systemd (le seul prérequis est une JVM 24+, les classes étant compilées avec
un `jvmTarget` 24).

### En un clic sous Proxmox VE (LXC Debian 13)

Deux scripts, tous deux conçus pour un template `debian-13-standard`
(`13.1-2_amd64` par défaut ; l'architecture du nœud est relevée via
`uname -m` et le template téléchargé est forcément du même arch) :

**1. Sur le nœud Proxmox** — demande **le nœud** puis **le VMID**, crée le
CT (4 Go / 4 cœurs / 16 Go, non privilégié, DHCP) et lance l'installation à
l'intérieur :

```bash
curl -fsSL https://raw.githubusercontent.com/iliasgws/gws-community-server/main/proxmox-install.sh | bash
```

- **nœud** : liste ceux de `/etc/pve/nodes` (défaut : le nœud courant) ;
  `pct` ne crée qu'en local, un nœud différent est donc relaisé par
  `ssh root@<nœud>` avec le même script et les mêmes variables.
- **VMID** : premier ID libre ≥ 100 dans tout le cluster (défaut entre
  crochets), revérifié contre les configs **CT et VM QEMU**
  (`/etc/pve/nodes/*/lxc/`, `qemu-server/`) plus un contrôle
  `pvesh get /cluster/nextid` — un ID pris (même une VM, même sur un autre
  nœud) arrête le script avant tout téléchargement, en indiquant le
  propriétaire et les options (autre ID, changer de nœud, `pct destroy`) ;
  une VM QEMU est refusée d'emblée car `pct` ne peut pas réutiliser son
  ID. Un CT déjà présent sur la cible repart en mise à jour.
- sans tty (cron, `pct exec`) : nœud local + premier VMID libre, sans
  question.
- réglages non interactifs : `GWS_NODE=casaos VMID=124 MEM=8192 DISK=32
  BRIDGE=vmbr0 STORAGE=local-lvm GWS_ORIGINS=https://parent.greenwood.example
  bash proxmox-install.sh`.
- le template est téléchargé via `pveam` s'il est absent (recherche sur tous
  les storages `dir`/`nfs` : déjà présent = aucun re-téléchargement) ; si le
  pin `13.1-2` échoue (404 miroir), le script retombe sur le plus récent
  **de la même architecture** — jamais sur l'autre arch. `pct create`
  reçoit un **volid** résolu (`local:vztmpl/…` via `pveam list`/`pvesm`),
  pas un simple nom de fichier, sinon PVE répond « can't find file » ;
  en dernier recours, `GWS_OSTEMPLATE=<volid>` force la référence.

**2. Dans le CT** (si vous l'avez créé vous-même) :

```bash
curl -fsSL https://raw.githubusercontent.com/iliasgws/gws-community-server/main/install.sh | bash
```

Ce que fait l'installateur :

- vérifie Debian 13 (amd64 ou arm64, déduit du nœud) + systemd et refuse de tourner sur l'hôte Proxmox ;
- optimise apt (sans recommends, sans cache de `.deb`, retries), crée un swap
  2 Go si la RAM est faible (recommandé : `--memory 4096 --swap 2048`) ;
- installe **Temurin JDK 24** dans `/opt/gws/jdk` (archive `x64` ou `aarch64`
  selon le nœud, empreinte SHA-256 vérifiée contre l'API Adoptium) — Debian 13
  ne fournit que le JDK 21, alors que les classes compilées ciblent la JVM 24 ;
- clone le dépôt (ou reprend le checkout courant), compile `installDist` avec
  un heap calibré sur la RAM, et publie la version dans
  `/opt/gws/releases/<date>/app` liée par `/opt/gws/community-server` (2
  dernières réleases conservées, rollback en recréant le lien) ;
- crée l'utilisateur `gws`, `/etc/gws/gws.env` (mode 600) avec un jeton de
  modération `GWS_ADMIN_TOKEN` généré à la première exécution, et les
  données dans `/var/lib/gws/communaute.json` ;
  pour activer le relais JEV, ajouter `OPENCODE_API_KEY=…` dans
  `/etc/gws/gws.env` puis `systemctl restart gws-community-server` ;
- installe et démarre `gws-community-server.service` (durcissement systemd :
  `ProtectSystem=strict`, `NoNewPrivileges`, capacités vidées), puis attend
  `GET /health` → 200 avant de résumer.

Journal : `journalctl -u gws-community-server -f`. Mise à jour : relancer le
même script. Désinstallation : `bash install.sh uninstall`
(`GWS_PURGE_DATA=1` pour effacer aussi les données).

