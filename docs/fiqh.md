# Riba, israf and zakat: sourced notes for in-app education

Prepared 2026-12-22. This is reference material, not a fatwa. Have a qualified scholar review the wording before launch.

## How each part was checked

- **Ayat text:** copied by script from the `quran-json` 3.1.2 package (Uthmani script). It was not compared letter by letter with quran.com or tanzil: both were unreachable from the shell. The page reader did confirm the openings of 2:275, 2:276 and 2:278 on quran.com, without vowel marks. Compare every ayah with quran.com or tanzil before release, and never let the language model write or repeat an ayah.
- **Hadith text, numbers and grades:** from the `hadith` 1.3.0 package, whose numbering follows sunnah.com. Only Muslim 1598 was also opened on sunnah.com. The other sunnah.com links are built from the numbers and were not opened.
- **Meanings** are short paraphrases by the author of this file, not a published translation.

## 1. Riba in the Quran

**[2:275](https://quran.com/2/275)** Trade is permitted and riba is forbidden; whoever stops keeps what is past.

> ٱلَّذِينَ يَأۡكُلُونَ ٱلرِّبَوٰاْ لَا يَقُومُونَ إِلَّا كَمَا يَقُومُ ٱلَّذِي يَتَخَبَّطُهُ ٱلشَّيۡطَٰنُ مِنَ ٱلۡمَسِّۚ ذَٰلِكَ بِأَنَّهُمۡ قَالُوٓاْ إِنَّمَا ٱلۡبَيۡعُ مِثۡلُ ٱلرِّبَوٰاْۗ وَأَحَلَّ ٱللَّهُ ٱلۡبَيۡعَ وَحَرَّمَ ٱلرِّبَوٰاْۚ فَمَن جَآءَهُۥ مَوۡعِظَةٞ مِّن رَّبِّهِۦ فَٱنتَهَىٰ فَلَهُۥ مَا سَلَفَ وَأَمۡرُهُۥٓ إِلَى ٱللَّهِۖ وَمَنۡ عَادَ فَأُوْلَـٰٓئِكَ أَصۡحَٰبُ ٱلنَّارِۖ هُمۡ فِيهَا خَٰلِدُونَ

**[2:276](https://quran.com/2/276)** Allah removes blessing from riba and makes charity grow.

> يَمۡحَقُ ٱللَّهُ ٱلرِّبَوٰاْ وَيُرۡبِي ٱلصَّدَقَٰتِۗ وَٱللَّهُ لَا يُحِبُّ كُلَّ كَفَّارٍ أَثِيمٍ

**[2:278](https://quran.com/2/278)** Believers are told to give up what remains of riba.

> يَـٰٓأَيُّهَا ٱلَّذِينَ ءَامَنُواْ ٱتَّقُواْ ٱللَّهَ وَذَرُواْ مَا بَقِيَ مِنَ ٱلرِّبَوٰٓاْ إِن كُنتُم مُّؤۡمِنِينَ

**[2:279](https://quran.com/2/279)** A stern warning; whoever repents keeps the principal, neither wronging nor wronged.

> فَإِن لَّمۡ تَفۡعَلُواْ فَأۡذَنُواْ بِحَرۡبٖ مِّنَ ٱللَّهِ وَرَسُولِهِۦۖ وَإِن تُبۡتُمۡ فَلَكُمۡ رُءُوسُ أَمۡوَٰلِكُمۡ لَا تَظۡلِمُونَ وَلَا تُظۡلَمُونَ

**[2:280](https://quran.com/2/280)** A debtor in hardship is given time, and forgiving the debt is better. Useful for the debt payoff screens.

> وَإِن كَانَ ذُو عُسۡرَةٖ فَنَظِرَةٌ إِلَىٰ مَيۡسَرَةٖۚ وَأَن تَصَدَّقُواْ خَيۡرٞ لَّكُمۡ إِن كُنتُمۡ تَعۡلَمُونَ

**[3:130](https://quran.com/3/130)** Do not consume riba, doubled and multiplied. Useful for explaining compounding.

> يَـٰٓأَيُّهَا ٱلَّذِينَ ءَامَنُواْ لَا تَأۡكُلُواْ ٱلرِّبَوٰٓاْ أَضۡعَٰفٗا مُّضَٰعَفَةٗۖ وَٱتَّقُواْ ٱللَّهَ لَعَلَّكُمۡ تُفۡلِحُونَ

**[4:161](https://quran.com/4/161)** Taking riba after being forbidden it is censured.

> وَأَخۡذِهِمُ ٱلرِّبَوٰاْ وَقَدۡ نُهُواْ عَنۡهُ وَأَكۡلِهِمۡ أَمۡوَٰلَ ٱلنَّاسِ بِٱلۡبَٰطِلِۚ وَأَعۡتَدۡنَا لِلۡكَٰفِرِينَ مِنۡهُمۡ عَذَابًا أَلِيمٗا

**[30:39](https://quran.com/30/39)** What is given to grow through people's wealth does not grow with Allah; zakat does.

> وَمَآ ءَاتَيۡتُم مِّن رِّبٗا لِّيَرۡبُوَاْ فِيٓ أَمۡوَٰلِ ٱلنَّاسِ فَلَا يَرۡبُواْ عِندَ ٱللَّهِۖ وَمَآ ءَاتَيۡتُم مِّن زَكَوٰةٖ تُرِيدُونَ وَجۡهَ ٱللَّهِ فَأُوْلَـٰٓئِكَ هُمُ ٱلۡمُضۡعِفُونَ

## 2. Riba in the hadith

| Reference | Grade in dataset | Meaning |
|---|---|---|
| [Sahih Muslim 1598](https://sunnah.com/muslim:1598) (Jabir) | Sahih | The one who takes riba, the one who pays it, its writer and its two witnesses are cursed, and are equal in it. |
| [Sahih al-Bukhari 2766](https://sunnah.com/bukhari:2766), [Sahih Muslim 89](https://sunnah.com/muslim:89) (Abu Hurayra) | Sahih | Consuming riba is counted among seven destructive sins. |
| [Sahih Muslim 1584e](https://sunnah.com/muslim:1584e) | Sahih | Six goods, gold and silver among them, are exchanged like for like and hand to hand; extra is riba. |
| [Sahih al-Bukhari 2400](https://sunnah.com/bukhari:2400) | Sahih | A person who can pay but delays a debt commits an injustice. |

Text of Muslim 1584e:

> الذَّهَبُ بِالذَّهَبِ وَالْفِضَّةُ بِالْفِضَّةِ وَالْبُرُّ بِالْبُرِّ وَالشَّعِيرُ بِالشَّعِيرِ وَالتَّمْرُ بِالتَّمْرِ وَالْمِلْحُ بِالْمِلْحِ مِثْلاً بِمِثْلٍ يَدًا بِيَدٍ فَمَنْ زَادَ أَوِ اسْتَزَادَ فَقَدْ أَرْبَى الآخِذُ وَالْمُعْطِي فِيهِ سَوَاءٌ

**Tone:** Muslim 1598 also covers the person who pays riba. The app's users may be trapped in debt, so pair it with 2:275 (what is past) and 2:280 (time for the debtor), not with shame.

## 3. Israf and tabdhir

**[7:31](https://quran.com/7/31)** Eat and drink, but do not go to excess.

> ۞يَٰبَنِيٓ ءَادَمَ خُذُواْ زِينَتَكُمۡ عِندَ كُلِّ مَسۡجِدٖ وَكُلُواْ وَٱشۡرَبُواْ وَلَا تُسۡرِفُوٓاْۚ إِنَّهُۥ لَا يُحِبُّ ٱلۡمُسۡرِفِينَ

**[25:67](https://quran.com/25/67)** The praised way to spend is neither wasteful nor stingy, but in between. **This is the best single ayah for the budget screen.**

> وَٱلَّذِينَ إِذَآ أَنفَقُواْ لَمۡ يُسۡرِفُواْ وَلَمۡ يَقۡتُرُواْ وَكَانَ بَيۡنَ ذَٰلِكَ قَوَامٗا

**[17:26](https://quran.com/17/26)** Give relatives, the poor and the traveller their due, and do not squander.

> وَءَاتِ ذَا ٱلۡقُرۡبَىٰ حَقَّهُۥ وَٱلۡمِسۡكِينَ وَٱبۡنَ ٱلسَّبِيلِ وَلَا تُبَذِّرۡ تَبۡذِيرًا

**[17:27](https://quran.com/17/27)** Squanderers are likened to brothers of the devils. Strong wording: avoid it in routine alerts.

> إِنَّ ٱلۡمُبَذِّرِينَ كَانُوٓاْ إِخۡوَٰنَ ٱلشَّيَٰطِينِۖ وَكَانَ ٱلشَّيۡطَٰنُ لِرَبِّهِۦ كَفُورٗا

**[17:29](https://quran.com/17/29)** Neither a hand tied to the neck nor fully open. Good for balance messages.

> وَلَا تَجۡعَلۡ يَدَكَ مَغۡلُولَةً إِلَىٰ عُنُقِكَ وَلَا تَبۡسُطۡهَا كُلَّ ٱلۡبَسۡطِ فَتَقۡعُدَ مَلُومٗا مَّحۡسُورًا

**[6:141](https://quran.com/6/141)** Give the due of the harvest and do not go to excess.

> ۞وَهُوَ ٱلَّذِيٓ أَنشَأَ جَنَّـٰتٖ مَّعۡرُوشَٰتٖ وَغَيۡرَ مَعۡرُوشَٰتٖ وَٱلنَّخۡلَ وَٱلزَّرۡعَ مُخۡتَلِفًا أُكُلُهُۥ وَٱلزَّيۡتُونَ وَٱلرُّمَّانَ مُتَشَٰبِهٗا وَغَيۡرَ مُتَشَٰبِهٖۚ كُلُواْ مِن ثَمَرِهِۦٓ إِذَآ أَثۡمَرَ وَءَاتُواْ حَقَّهُۥ يَوۡمَ حَصَادِهِۦۖ وَلَا تُسۡرِفُوٓاْۚ إِنَّهُۥ لَا يُحِبُّ ٱلۡمُسۡرِفِينَ

**Hadith with a grading problem.** The well-known report about eating, giving charity and dressing without israf or pride is in Sunan an-Nasa'i 2559 and Sunan Ibn Majah 3605. The dataset grades **both as da'if (weak), by Darussalam**. Other scholars may grade it differently; that was not checked. Do not show it as an authentic hadith without a scholar's advice. 7:31 and 25:67 carry the same point.

> كُلُوا وَتَصَدَّقُوا وَالْبَسُوا فِي غَيْرِ إِسْرَافٍ وَلاَ مَخِيلَةٍ (an-Nasa'i 2559, graded da'if in this dataset)

## 4. Rulings on bank interest

### Bodies that forbid it

- **International Islamic Fiqh Academy (OIC), Resolution 10 (10/2)**, Jeddah, 22 to 28 December 1985. Extra charged for extending a matured debt is riba, and so is interest set at the start of a loan. It also calls for Sharia-compliant institutions. Source: <https://iifa-aifi.org/en/32234.html>
- **Al-Azhar's Islamic Research Academy, second conference**, Cairo, Muharram 1385 AH (May 1965). It ruled that interest on every kind of loan is forbidden riba. The page reports 85 scholars from 35 countries. This is a **secondary source**; the original text of the decision was not opened. Source: <https://www.en.mugtama.com/index.php/islam-and-life/fatwas-and-rulings/item/45347-why-bank-interests-are-worse-than-pre-islamic-usury-2>
- **Fiqh Council of the Muslim World League**, Mecca, March 1986: income from riba interest is unlawful. Same secondary source.
- **AAOIFI:** **not verified.** No AAOIFI standard was opened. Do not cite AAOIFI in the app until someone checks the text and the standard number.

### The differing Egyptian view

**Dar al-Ifta al-Misriyyah, Fatwa 5111**, 25 August 2020, Dr Shawki Allam: dealing with banks, taking their returns and spending them on permitted things is allowed. Source: <https://www.dar-alifta.org/ar/fatwa/details/15661/>

- It treats the bank relationship as financing (*tamwil*), not a loan, so the return is not loan interest.
- It treats deposits, savings books and investment certificates as new investment contracts.
- It says scholars differed, and that Banking Law 88 of 2003 and its 2004 regulations settled the classification.
- The page does not directly address a pure cash loan or credit card interest. **Do not claim that it permits or forbids them.**

### What the app may say

The request was to describe interest as haram. That is the ruling of the bodies in the first list, but Egypt's official fatwa body permits bank dealings of the kind described above. Stating "haram" as undisputed would be inaccurate.

Suggested English: "Major fiqh bodies, including the International Islamic Fiqh Academy, rule that interest on loans is riba and forbidden. Egypt's Dar al-Ifta takes a different view on some bank dealings. Ask a scholar you trust."

Suggested Arabic: «قرر مجمع الفقه الإسلامي الدولي وغيره أن فوائد القروض ربا محرّم، ولدار الإفتاء المصرية رأي مختلف في بعض المعاملات البنكية. اسأل من تثق بعلمه.»

The financial harm of compounding can be stated without any dispute, using the user's own numbers.

## 5. Zakat on money: basics

- **Rate and year, from the hadith:** [Sunan Abi Dawud 1573](https://sunnah.com/abudawud:1573) (graded sahih by al-Albani in the dataset). Once a year has passed, 200 dirhams owe 5 and 20 dinars owe half a dinar. Both are 1/40, or **2.5%**. The narrator was unsure whether one phrase, about amounts above the threshold, goes back to the Prophet.
- **Silver floor:** [Sahih al-Bukhari 1405](https://sunnah.com/bukhari:1405): nothing is due under five *awaq*.
- **Year:** a lunar year (*hawl*), about 354 days. Do not use 365.
- **Gold nisab in Egypt:** Dar al-Ifta has a fatwa on why nisab is reckoned on **21 karat** gold: <https://www.dar-alifta.org/ar/fatwa/details/21692/>. Only its title was seen.
- **85 grams:** the common modern figure for 20 dinars. It was **not confirmed in an opened source**. Read these before coding it: <https://www.dar-alifta.org/ar/fatwa/details/18349/>, <https://www.dar-alifta.org/ar/fatwa/details/16827>
- **Open questions for a scholar:** gold or silver nisab, whether debts are deducted first, and how certificates and long-term deposits are treated.

Make the nisab grams, karat and gold price editable settings, each with its source and date.
