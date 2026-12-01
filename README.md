# Michi — o caminho dos hábitos

App de hábitos para iPhone. O GitHub Actions compila o `Michi.ipa` a cada envio;
baixe em **Actions › Gerar Michi.ipa › Artifacts** e instale com o Sideloadly.

## Android

O mesmo app (`ios/Michi/Web/index.html`) dentro de uma casca Kotlin em `android/`.
O workflow **Gerar Michi Android** compila a cada envio e entrega em
**Actions › Gerar Michi Android › Artifacts**:

- `Michi-X.YY.apk` — instala direto no celular.
- `Michi-X.YY.aab` — o arquivo que a Play Store pede.

A versão vem do `const VERSION` do index.html (1.34 → versionCode 1034).

**Chave de assinatura (uma vez só):** em Settings › Secrets and variables › Actions,
crie os secrets `MICHI_KEYSTORE_BASE64`, `MICHI_KEYSTORE_PASSWORD`, `MICHI_KEY_ALIAS`
e `MICHI_KEY_PASSWORD`. Guarde o `michi-release.jks` fora do repositório: sem ele não
dá para atualizar o app depois.

**Publicar o APK em Releases:** Actions › Gerar Michi Android › Run workflow › marcar
"Publicar".
