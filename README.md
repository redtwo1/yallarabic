# yallarabic — MyCima provider

This repository contains CloudStream-style providers for Arabic streaming sites.

Included here:
- providers/MyCimaProvider.kt — provider adapted for https://cima.wecima.show (movies + series).
- Add the file into your CloudStream provider folder or integrate into your app.

Usage:
- Ensure project has OkHttp and Jsoup dependencies.
- Build and test using example URLs:
  - Category (series): https://cima.wecima.show/category/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa/
  - Example series: https://cima.wecima.show/series/%d9%85%d9%88%d8%b3%d9%85-1-grey-anatomy/
  - Example episode: https://cima.wecima.show/watch/%d9%85%d8%b4%d8%a7%d9%87%d8%af%d8%a9-%d9%85%d8%b3%d9%84%d8%b3%d9%84-grey-anatomy-%d9%85%d9%88%d8%b3%d9%85-1-%d8%ad%d9%84%d9%82%d8%a9-1/

Notes:
- Some embeds require host-specific resolvers. Add resolvers for known hosts if needed.
- If the site uses dynamic tokens in JS, share HAR or player JS and I will port token logic.
