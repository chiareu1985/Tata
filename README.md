# Ghezli

Joc de petrecere în română: ții telefonul la frunte, prietenii îți dau indicii, tu ghicești cuvântul.

- Înclini telefonul **în jos** (ecranul spre podea): corect. **În sus**: pas.
- Fără senzor de mișcare apar butoanele „Pas” și „Corect”; la calculator merg și săgețile sus/jos.
- **Mix**: pe rând, câte un cuvânt din fiecare categorie. La fel merge și dacă alegi doar câteva.
- **Pe echipe**: 2–6 echipe de 2, 3 sau 4 persoane, ori fiecare singur, cu nume, scor și câștigător. Jocul început se păstrează.
- Un cuvânt nu se repetă până nu s-au terminat toate din categoria lui.

`index.html` este jocul, `cuvinte.js` este lista de cuvinte (peste 1100, în 12 categorii).
Înclinarea are nevoie de o adresă `https://`; nu merge dacă deschizi fișierul direct pe telefon.

## Aplicația Android

`android/` conține aplicația: jocul la pachet, fără internet, cu înclinarea citită direct de la accelerometru.
`ANDROID_HOME=… KEYSTORE=… KEYPASS=… VER=2 android/build.sh` produce `android/ghezli.apk`.
Pentru actualizări peste aplicația instalată trebuie aceeași cheie de semnare și un `VER` mai mare. Cheia nu se pune în git.
