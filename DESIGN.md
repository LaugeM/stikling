---
name: Stikling
description: A plant and propagation tracker built for one hand at the potting bench.
colors:
  potting-green: "#2f7d4f"
  deep-moss: "#1f5a37"
  leaf-tint: "#e6f2ea"
  clay: "#b85c38"
  clay-soft: "#f6e6dc"
  alert: "#b3261e"
  alert-soft: "#fbe3e0"
  paper: "#f6f7f4"
  surface: "#ffffff"
  border: "#dde3dc"
  ink: "#1d2520"
  muted-ink: "#5f6b63"
typography:
  headline:
    fontFamily: "'Bricolage Grotesque', system-ui, sans-serif"
    fontSize: "2rem"
    fontWeight: 700
    lineHeight: 1.1
    letterSpacing: "-0.02em"
  count:
    fontFamily: "'Bricolage Grotesque', system-ui, sans-serif"
    fontSize: "1.4rem"
    fontWeight: 700
    lineHeight: 1
    letterSpacing: "-0.02em"
  title:
    fontFamily: "'Bricolage Grotesque', system-ui, sans-serif"
    fontSize: "1.125rem"
    fontWeight: 600
    lineHeight: 1.3
  name:
    fontFamily: "'Bricolage Grotesque', system-ui, sans-serif"
    fontSize: "1.0625rem"
    fontWeight: 600
    lineHeight: 1.4
  body:
    fontFamily: "system-ui, -apple-system, 'Segoe UI', Roboto, sans-serif"
    fontSize: "1rem"
    fontWeight: 400
    lineHeight: 1.5
  label:
    fontFamily: "system-ui, -apple-system, 'Segoe UI', Roboto, sans-serif"
    fontSize: "0.85rem"
    fontWeight: 600
    letterSpacing: "0.03em"
  caption:
    fontFamily: "system-ui, -apple-system, 'Segoe UI', Roboto, sans-serif"
    fontSize: "0.875rem"
    fontWeight: 400
    lineHeight: 1.4
  meta:
    fontFamily: "system-ui, -apple-system, 'Segoe UI', Roboto, sans-serif"
    fontSize: "0.8rem"
    fontWeight: 400
    lineHeight: 1.4
  micro:
    fontFamily: "system-ui, -apple-system, 'Segoe UI', Roboto, sans-serif"
    fontSize: "0.75rem"
    fontWeight: 400
rounded:
  control: "0.6rem"
  sm: "0.5rem"
  md: "0.6rem"
  lg: "0.75rem"
  xl: "0.9rem"
  full: "50%"
  pill: "999px"
spacing:
  xs: "0.3rem"
  sm: "0.5rem"
  md: "0.75rem"
  lg: "1rem"
  xl: "1.25rem"
  "2xl": "1.75rem"
components:
  button-primary:
    backgroundColor: "{colors.potting-green}"
    textColor: "#ffffff"
    rounded: "{rounded.control}"
    padding: "0.375rem 0.75rem"
  button-primary-hover:
    backgroundColor: "{colors.deep-moss}"
    textColor: "#ffffff"
  button-outline:
    backgroundColor: "transparent"
    textColor: "{colors.deep-moss}"
    rounded: "{rounded.control}"
    padding: "0.375rem 0.75rem"
  item-card:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.ink}"
    rounded: "{rounded.lg}"
    padding: "0.7rem"
  item-thumb:
    backgroundColor: "{colors.leaf-tint}"
    textColor: "{colors.potting-green}"
    rounded: "{rounded.md}"
    size: "3.5rem"
  item-thumb-plant:
    backgroundColor: "{colors.clay-soft}"
    textColor: "{colors.clay}"
    rounded: "{rounded.md}"
    size: "3.5rem"
  day-thumb:
    backgroundColor: "{colors.leaf-tint}"
    textColor: "{colors.deep-moss}"
    typography: "{typography.count}"
    rounded: "{rounded.md}"
    size: "3.5rem"
  fab:
    backgroundColor: "{colors.potting-green}"
    textColor: "#ffffff"
    rounded: "{rounded.full}"
    size: "3.5rem"
  stage-badge:
    backgroundColor: "{colors.leaf-tint}"
    textColor: "{colors.deep-moss}"
    typography: "{typography.caption}"
    padding: "0.35em 0.65em"
  detail-card:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.ink}"
    rounded: "{rounded.lg}"
    padding: "1rem"
  empty-state:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.muted-ink}"
    rounded: "{rounded.lg}"
    padding: "2.5rem 1rem"
  empty-state-first-run:
    backgroundColor: "{colors.leaf-tint}"
    textColor: "{colors.ink}"
    rounded: "{rounded.lg}"
    padding: "2rem 1.25rem 2.25rem"
  nav-link-active:
    backgroundColor: "transparent"
    textColor: "{colors.deep-moss}"
    height: "3.5rem"
  nav-icon-active:
    backgroundColor: "{colors.leaf-tint}"
    rounded: "{rounded.pill}"
---

# Design System: Stikling

## Overview

**Creative North Star: "The Potting Bench"**

A potting bench is a working surface. Things are within reach, nothing is precious, and the person using it knows exactly what they are doing. The expertise shows in the labels and the dates, not in the decoration. Stikling should feel like that bench: warm, hands-on and unbothered, run by someone with soil under their fingernails who still knows precisely how many days that corm has been on the riser.

The tension that defines this system is warm and precise at the same time. The data is genuinely experimental, with mediums compared and days counted, but nothing about the interface should feel clinical or sterile. Numbers are rendered exactly and never decorated. Everything around them is soft, green and welcoming.

The first build was quieter than this target: white cards, thin grey borders, small muted labels, and one green used sparingly. The design refresh closed most of that gap with two changes the owner approved. Headings, names, counts and buttons now use a display typeface, Bricolage Grotesque, whose slightly handmade shapes and narrow widths recall the print on a nursery plant label. And clay, the colour of a terracotta pot, joined the green as a second material: green is what grows and what you can tap, clay is the pot a plant lives in. The one confirmed rejection still stands: no neon gradients over black, no glow shadows, no frosted glass.

**Key Characteristics:**
- Phone first, one hand. On a wide screen the tabs become a side menu, and lists and plant pages use the width.
- Two materials: green for growth and actions, clay for plants in pots, both against warm neutrals.
- A display face for anything read at a glance: titles, names, day counts, buttons.
- The days a propagation has been going are the biggest number on its row and its page.
- Flat surfaces separated by tone and a hairline, not by shadow.
- Stroked line icons throughout, never filled.
- A full dark theme that is a real second skin, not a filter.
- Exact values shown plainly: counts, days, stages, measurements.

## Colors

Green carries the system, in three strengths. Clay is the second material, in two strengths, and it has one job. Both sit on warm off-white neutrals that keep the app from reading as clinical.

### Primary
- **Potting Green** (`#2f7d4f`): the working accent. Primary buttons, the add button, the icon inside a thumbnail, the active tab underline, and the border a card takes on when hovered or focused. In dark mode it lightens to `#5fb883` so it still carries against a near-black page.
- **Deep Moss** (`#1f5a37`): the reading green. Links, active navigation labels, the app title, and any number that deserves emphasis such as a rooted count or a days-to-root figure. It exists because Potting Green does not have the contrast to be read as small text. In dark mode it swaps role and becomes the lighter `#86d1a4`.
- **Leaf Tint** (`#e6f2ea`): the tinted surface. Photo placeholders, thumbnail backgrounds, stage and moisture badges, the reminder strip on Today, and the selected state of a plant card. This is the token that does the warming, and it is currently under-used. In dark mode it becomes the deep `#1f3327`.

### Secondary
- **Clay** (`#b85c38`): the terracotta pot. The icon and placeholder colour for anything that is a plant, meaning the plant list thumbnails and the plant page tile, so plants and propagations tell apart at a glance even without photos. Dark mode `#e08a64`.
- **Clay Soft** (`#f6e6dc`): the tinted clay surface behind a plant's placeholder icon. Dark mode `#36241b`.

### Alert
- **Alert** (`#b3261e`) and **Alert Soft** (`#fbe3e0`): pests and anything overdue. Deliberately redder than clay, so an outbreak never reads as just another plant. Used for pest badges, the due date on a treatment, the tile of an open pest case, a propagation that is slower to root than usual, and every delete button and error message: Bootstrap's danger colour points at Alert, so the app has one red. Dark mode `#ff978b` and `#3d1c1a`.

### Neutral
- **Paper** (`#f6f7f4`): the page. Warm off-white, never pure white, so cards can sit on top of it without a shadow. Dark mode `#121814`.
- **Surface** (`#ffffff`): cards, the header, the bottom navigation, form field backgrounds. Dark mode `#1a221d`.
- **Border** (`#dde3dc`): every hairline. Card edges, dividers between list rows, the line under the tab strip. Dark mode `#2c3830`.
- **Ink** (`#1d2520`): body text. Nearly black, with green in it. Dark mode `#e3e9e4`.
- **Muted Ink** (`#5f6b63`): the supporting voice. Species lines, timestamps, section labels, inactive navigation, placeholder text, empty-state copy. Dark mode `#9aa89f`.

### Named Rules

**The Two Materials Rule.** Green means growing and acting: buttons, links, selection, stages, rooted counts. Clay means a plant in a pot, and nothing else. It never fills a button and never marks a state, with one exception: a favourite's star is filled Clay, because a favourite is about the plant itself, and green or red would read as a stage or a problem. The second exception is the room map's two scales, blue for Last watered and dark to yellow for Light, which are the only blue and yellow in the app and stay on the map. Red means pests and danger. A fourth hue has no job to do.

**The Warm Neutral Rule.** No neutral in this system is a pure grey. Every one of them carries green. A `#f5f5f5` or a `#888` anywhere in this app is a bug, because it is the fastest way to turn the bench back into a clinic.

**The Two Greens Rule.** Potting Green fills, Deep Moss reads. Never set small text in Potting Green, and never fill a large area with Deep Moss.

## Typography

**Display Font:** Bricolage Grotesque, self-hosted from `wwwroot/fonts` as one variable woff2 (latin, weights 200 to 800, widths 75% to 100%) so it works offline. It is under the SIL Open Font License, which sits next to it.
**Body Font:** system-ui (with -apple-system, 'Segoe UI', Roboto, sans-serif)

**Character:** the display face does the talking and the system font does the reading. Bricolage is used for what you glance at: page titles, plant and propagation names, card headings, day counts, buttons, tabs and the navigation labels. Everything read as prose, every form label and every meta line stays in the system font, which keeps longer sessions calm and keeps the app feeling native. Bricolage has no italic, so anything that has to be italic (species lines, notes) stays in the system font.

### Hierarchy
- **Headline** (Bricolage 700, 2rem, 92% width, -0.02em): the page title, one per screen. On a detail page the name is 1.75rem and wraps rather than truncating, because a cultivar name is allowed to be long.
- **Count** (Bricolage 700, 1.4rem, 80% width, tabular figures): the day count in a propagation row's tile, and 2.25rem in the tile on a propagation page. Narrow so three digits still fit.
- **Title** (Bricolage 600, 1.125rem): card headings and form fieldset legends.
- **Name** (Bricolage 600, 1.0625rem): the name on a list row.
- **Body** (400, 1rem, 1.5 line-height): everything read as prose. Notes preserve their line breaks.
- **Label** (600, 0.85rem, uppercase, 0.03em tracking, Muted Ink): the section marker. Groupings on Today, propagation stage groups, subheadings inside a detail card, and the date heading on a timeline day. It is the most distinctive type decision in the app and it is applied consistently.
- **Caption** (400, 0.875rem): supporting lines. The species line under a plant name is set in italic here, which is correct botanical practice and the one piece of real typographic manners in the app.
- **Meta** (400, 0.8rem): the small line on a list row (origin, room, "day 24"), timeline entry heads, and the day on an activity line. The smallest size anything is read at.
- **Micro** (0.75rem): only for words that sit under something bigger and are never read on their own, like the tab labels in the bottom bar and "days" under a day count.

Some newer screens use sizes between these steps (0.9rem, 0.95rem, 0.8125rem). They are left as they are, but new text takes one of the steps above, and a screen that is reworked moves its in-between sizes to the nearest step.

### Named Rules

**The Quiet Label Rule.** Section headings are small, uppercase and muted. They mark structure without competing with the content beneath them. They are never coloured, never large, and never heavier than 600.

**The Italic Species Rule.** Genus and species are set in italic wherever they appear. Cultivar names are not.

**The Glance Rule.** Bricolage is for things read at a glance, the system font for things read line by line. If a new element is a sentence, it is system font.

## Layout

A single column, phone first. The content column is capped at 48rem and centred, with 1rem of side padding. The app shell fills `100dvh` and splits into a sticky header, a flexible content area, and a fixed bottom navigation. Bars fixed across the screen, like the update banner and the action bars, pad themselves to the same column, so their contents line up with the page instead of sitting at the window edges.

On a wide screen, from 64rem (a computer, or a tablet held sideways), the layout changes once. The bottom navigation becomes a 14rem menu down the left side and the header goes away, since the menu carries the wordmark and Settings. The side padding grows to 2rem. Forms (except the two long forms below) and the other reading pages keep the 48rem column, centred in the space beside the menu, because they don't read better any wider. The pages that use the room ask for it with `@layout WideLayout`, which widens the column to 72rem:

- **A plant's page** is two columns, never three: on the left the plant and its facts (the cover photo, the name and the badges, then About this plant with About the species folded out under it and the cards that follow), and beside them its history, with room for photos worth looking at. From 44rem of the page's own width the columns are `clamp(18rem, 34%, 30rem)` and the rest, with the head and the facts one under the other in the first and the history spanning every row in the second. A phone stacks the blocks in markup order and opens the facts from one whole-row **About this plant** button, with the date it came and what it grows in in quiet text on the right, since a Details link is one tap too many. Photo, Note, Care and Cutting head the history with the three dots, instead of being pinned to the bottom. The dots open eight rows, each one thing to do with the plant, and the rows with several actions fold out a shorter list with a back row at the top. On a wide screen the columns follow the width of the page's container, not the screen, so the page fits wherever it is shown.
- **A propagation's page** splits like an older plant page: a profile column of 16 to 22rem with the cover photo, name and facts, and the history beside it. From 76rem it takes a third column for the details (shown open, with no Details link), files, growth and the danger zone, with the page capped at 96rem.
- **The plant table** takes the whole width beside the menu instead of 72rem.
- **The Plants and Propagations lists** take the whole width beside the menu and flow their rows into a grid of columns at least 20rem wide, and the grid view's tiles into as many columns as fit. The round add button becomes a labelled button next to the title, here and on Pests. On Plants a labelled outline "Add photos" button sits beside it on a wide screen, and on a phone Add photos is under More. On a phone the search and the status stand above the list, and the room, the sorting, the view and the chips fold behind Filters. The title row holds only the title, the count and those buttons. From 64rem the filters share one line above the list. From 80rem they move into a filter column about 17rem wide down the left, which stays in place while the list scrolls and scrolls on its own when it is taller than the screen, and all three views (list, grid, table) fill the space beside it. On Plants the column opens with Water plants as a full-width outline button. The filters follow, stacked in their phone order with a small Muted Ink heading over each group of chips, and Clear filters as a link while anything narrows the list. The page's links come last, as quiet rows with a stroked icon like the menu's rows: Flowering, Share as text, Collection, Wishlist and Select on Plants, and Swap, Results and Select on Propagations. The markup keeps the phone order. From 96rem a click on a plant or propagation opens it in a pane beside the list: the list is a column of about 24rem that stays in place, and the plant page fills the rest with its own columns. The open row is marked as selected, the filters fold into a Filters button at the top of the list, and the pane has a round close button and an Open page link at the top.
- **Today** takes the whole width beside the menu. The heading, reminders and the away block stay on top across the width, with the date and, on its right, the links to the week ahead and, when you can edit, Going away?. Below them, what needs doing sits in a main column with its rows flowing into columns at least 24rem wide, and Worth a look closes that column, with its rows flowing the same way, whether or not anything is due. While away or on quiet time Today leaves Worth a look out, like everything else that asks for something. The Water section opens with one Start the round card: a Leaf Tint border, the count of plants to check in bold with a quiet line under it, and a primary Start the round button on the right. Each plant row carries one fact (a meter reading, or days since the last watering) with worded Watered and Still wet outline buttons and a small dots button for Later; on a row at least 30rem wide the card and the buttons sit on one line, narrower the buttons sit under the text, and a row never grows past two lines. An answered row stays where it was, with a tick line (Watered, Still wet or Put off until a day) and an outline Undo button. The photo round is one row in this column, right after Water. The rest (Lately, a year ago, the anniversary, notes coming back, Your year) is only things to read: from 80rem it sits in a Surface panel with a hairline edge and small upper-case Label headings beside the main column, and under it before that, so a tablet held sideways doesn't get two narrow columns. On a phone the order is the same: what needs doing, then Worth a look, then the rest. Only a Today with nothing in either column goes back to the centred 48rem column of the other reading pages. The markup keeps the phone order.
- **Pots, Fertiliser and products, Soil mixes, Feed mixes and Sellers** flow their rows into cards in columns at least 20rem wide. On Pots a card is one name: the name as its heading and its sizes as whole-row buttons inside, divided by hairlines, so a set of nursery pots and a single outer pot each make one card, and each size row opens a sheet with that pot's actions (photo, shopping list, edit, delete last in Alert). The text above them and the form to add one keep 40rem.
- **Pest cases and problems** split in two like the plant page: the case and its facts in a column of 16 to 22rem, the updates beside it.
- **The plant and propagation forms** split in two from 80rem: the fields people fill in first on the left (for a plant its name, its room and where it came from, then a photo or About it; for a cutting its name, what it is and how it was started, and only then where it came from, a photo or About it), and More details with its folding sections on the right, so opening a section only makes its own column longer. A plant's light where it stands is one of those sections, since the room above it already says most of it. The errors and the Save bar span both, the bar with a shade deeper edge than a hairline and clear air above it, since cards pass under it as the page scrolls. Below 80rem they keep the 48rem column, since two columns of about 22rem are too narrow for these fields. The markup keeps the phone order. The shorter forms keep 48rem.
- **Settings** has a list of its sections 15rem wide down the left, which stays in place, and only the open section on the right at 40rem. Its rows look like the menu's. The section comes from `?section=`, and a wide screen opens the first section when the address has none. On a phone below 64rem one section shows at a time: with no section in the address the page lists the sections as Settings Rows, each with a quiet line of what it holds, and with one it shows only that section under a back link to Settings, its heading in the page title style.
- **Help**: the hub uses the whole width. It has the title, the line under it and the search box across the top, then Start here, the six answers worth reading first, which fold open in place, then the 13 topics in four bands as Settings rows with a stroked icon, the title and the topic's line, then a few guides with All guides and Write to me. The bands run two across from 64rem and four from 96rem, with Start here on the left and the guides on the right above them. One topic at `/help/{topic}`, and a search, put the 13 topics in a list 15rem wide down the left, which stays in place and marks the topic in view, with the questions at 44rem beside it, 61.5rem in all, as on Settings. From 96rem a topic or a search reads like Plants with a plant open: the topics, a column of questions 24rem wide that stays in place and scrolls on its own, and a reading pane filling the rest with the selected answer at 46rem. A phone is one column, and a question folds open where it stands.
- **Water plants** takes the whole width beside the menu while a round runs. Picking the rooms and the summary at the end are short, so they keep the centred 48rem column. The plants flow into columns, two across on a large screen with the meter, whose 0 to 10 row needs 40rem to stay on one line, and three across with Feel the soil. The text parts (lead lines, the way of checking and the feed) keep to 48rem, left aligned with the plants.
- **A room or spot's page** takes the whole width beside the menu: one column, since the name and the buttons want the width and the plants read better in a grid under their spot.

- **A room's map** takes the whole width beside the menu and fills the height of the window with the drawing, which stays in place. The view, the card and the list are in a column of 20 to 27rem beside it. Arranging a room splits the same way, with the choices in 22 to 30rem.
- **A shelf photo** takes the whole width beside the menu, since it is looked at closely. The photo grows to fill what is left of the row, up to 80dvh tall, with the list of marks in a column of 16 to 22rem beside it.

Where the navigation is lives in CSS variables on `:root`: `--pa-nav-bottom` is how far up from the bottom a fixed bar sits, and `--pa-nav-side` is how far in from the left. A new fixed element uses them, rather than the 3.5rem of the bottom bar, and then works on both.

Safe-area insets are respected everywhere it matters: the header pads for the notch, and the bottom navigation and every element anchored above it pad for the home indicator. This is a real strength of the built system and should not be dropped when new fixed elements are added.

Vertical rhythm runs on a rem scale of 0.3, 0.5, 0.75, 1, 1.25 and 1.75. Sections separate at 1.75rem, cards at 1rem, list rows at 0.6rem.

There are two breakpoints. At 48rem the detail hero stops bleeding to the screen edges and gains a radius. At 64rem the layout goes wide, as above. Both a plant's page and a propagation's page stay at two columns whatever the width. Everything else is fluid. Lists reserve 5rem of trailing padding so the add button never covers the last row.

### Named Rules

**The Thumb Rule.** On a phone, anything tapped often lives in the bottom third. The navigation, the add button and the action bars are all anchored there. The top of the screen is for reading, not for reaching. A wide screen is used with a mouse or held in two hands, so there the actions sit next to what they act on instead.

**The Safe Area Rule.** Any element fixed to the bottom adds `env(safe-area-inset-bottom)` to its own padding, and anything stacked above it offsets by the height of what it sits on. Nothing is allowed to hide under a home indicator.

## Elevation & Depth

This system is flat and separates by tone. A card is visible because Surface sits on Paper and a hairline Border traces its edge, not because it casts a shadow. Depth is built from steps of colour, which is the only approach that behaves the same in both themes: a shadow that reads convincingly on warm off-white all but disappears on a near-black page, and this app ships both.

Shadows are reserved for genuine floating: elements that overlap the page rather than sit in it.

### Shadow Vocabulary
- **Floating action** (`box-shadow: 0 4px 12px rgb(0 0 0 / 0.25)`): the round add button, which hovers over scrolling content.
- **Anchored bar** (`box-shadow: 0 -4px 12px rgb(0 0 0 / 0.08)`): bars pinned above the bottom navigation, meaning the update banner, the bulk action bar and the reply bar on Compare, and the tour card. The shadow points upward because the light is above and the bar sits below the content it covers. Everything built on `.form-bar` — the Save bar of a long form, and the footers of sheets and imports — takes more, since whole cards can pass under it: `--pa-bar-shadow`, a shade deeper and further up, and a top edge in `--pa-bar-edge`, which is Border deepened with a little Ink so the line stays crisp over a card of the same colour. Both are tokens, so each theme has its own, and a shadow on a near-black page is the deeper of the two before it reads at all.
- **Focus ring** (`box-shadow: 0 0 0 0.2rem rgba(var(--bs-primary-rgb), 0.25)`): every focused input and control, and the list rows, tiles and plant names that the arrow keys move along. `--bs-primary-rgb` holds three numbers with commas, so the ring has to be written with `rgba(` and commas; the space and slash form computes to nothing. Inside a block that clips its corners, like a folding section or a Help question, the same ring is drawn `inset`. This is a state rather than elevation, but it shares the mechanism and must never be removed.

### Named Rules

**The Flat-By-Default Rule.** Surfaces are flat at rest. If a new component wants a shadow, the honest questions are whether it overlaps other content and whether it would still read in dark mode. If either answer is no, use tone and a hairline instead.

**The Tonal Depth Rule.** Warmth and depth are added by moving between Paper, Surface and Leaf Tint, not by adding shadows. This is the intended route out of the current restraint.

## Shapes

Soft and consistent, with radius carrying the softness the palette has not yet been allowed to.

- **Cards and panels** use 0.75rem: list rows, detail cards, form fieldsets, the composer, the empty state.
- **Small tiles** use 0.6rem for thumbnails and timeline entries, and 0.5rem for photo tiles in a grid.
- **Large surfaces** use 0.9rem: the detail icon, and the detail hero once it is no longer edge to edge.
- **Controls** use 0.6rem, set through Bootstrap's `--bs-border-radius`, so buttons and fields match the thumbnails.
- **Pills** (999px) are for chips, the experiment bars and the tile behind the active navigation icon.
- **Circles** are reserved for icon-only buttons: the add button, the search magnifier in the header, the delete button on a timeline entry, and the remove button on a photo. The one other circle is a pot's photo at the start of its chip in the pot picker, which follows the round end of the pill.

Borders are always exactly 1px and always Border, with two deliberate exceptions: a panel awaiting a decision is outlined in Potting Green, and an empty state uses a dashed border so it reads as a placeholder rather than as content.

Arrows are icons too: the back links and the photo viewer use a stroked chevron, never a "‹" typed as text. Icons are inline SVG, stroked and never filled, at stroke widths from 1.5 to 2.25 with round caps and joins. There are no icon fonts and no icon library.

### Named Rules

**The Stroked Icon Rule.** Every icon is a stroked outline with round caps, drawn inline as SVG and coloured with `currentColor`. No filled glyphs, no icon fonts, no two-tone icons.

**The Hairline Rule.** Borders are 1px. A thicker border has to mean something specific, and these do: the 2px underline on an active tab, the 2px Potting Green edge of a picked tile (a pot in the picker, a photo that is shown on the public page), the 2px ring of a dot that sits on a photo or a track (a shelf dot, a sitter's visit), the 2px Ink rule under the title of a printed sheet, the 2px Border line down the left of a room's spots in the room picker, which sets them under their room, and the 2px focus outline. Tick boxes, badges and cards stay at 1px.

## Rules the Tests Check

A few rules are checked by `GuardrailTests` in `tests/Stikling.Core.Tests`, so breaking one fails the build instead of a screen:

- **Tokens are defined.** Every `var(--pa-*)` in a stylesheet under `src/Stikling.Web` has a definition somewhere in those stylesheets. A typo in a token name otherwise falls back silently to nothing.
- **A new tab says so.** A link with `target="_blank"` carries the visually hidden "opens in a new tab" text (`Strings.Common.OpensInNewTab`) inside it, so a screen reader announces it.
- **Sheets and overlays are `<dialog>` elements.** The `Sheet` component and the full-screen views (photo viewer, camera, compare, label scan) use the native element, which gives focus handling, Escape and the modal state. Nothing in the app uses `role="dialog"` on another element.

## Components

### Buttons
- **Shape:** rounded at 0.6rem, the same as a thumbnail.
- **Label:** Bricolage at weight 600.
- **Primary:** Potting Green fill with white text, deepening to Deep Moss on hover and active. In dark mode the label flips to a near-black ink (`#0f1a13`) because the lighter green cannot carry white text.
- **Outline:** Deep Moss text on a Potting Green hairline, filling with Potting Green on hover.
- **One primary at a time:** a page, a sheet or a panel has at most one primary button, for the thing most people came to do. The other buttons are outline, also when each row of a list has its own.
- **Focus:** the focus ring above, on every control, always.

### Cards and Containers
- **Corner Style:** 0.75rem.
- **Background:** Surface on Paper.
- **Shadow Strategy:** none. See Elevation & Depth.
- **Border:** 1px Border, switching to Potting Green when a card is hovered, focused or selected. A selected card also fills with Leaf Tint.
- **Internal Padding:** 1rem for detail cards and form fieldsets, 0.7rem for list rows.

### List Row
The signature component, shared by plants and propagations. A 3.5rem tinted thumbnail, then a name at weight 600, a species line in italic Muted Ink, and a meta line of small facts. All three text lines truncate to one line with an ellipsis, so a row never changes height and a long list stays scannable.

The thumbnail holds either a photo cropped to fill or, when there is no photo, a stroked icon: a sprout in Clay on Clay Soft for a plant, a glass in Potting Green on Leaf Tint for a finished propagation (one still going shows its day count instead), and a bug in Alert on Alert Soft for an open pest case. Rows separate by 0.6rem of space, and a row scales to 98.5% while pressed.

On the Plants list, in the list and grid views, a press and hold on a phone or a right-click opens the quick actions sheet: the plant's name as the title, then Water, Add a note and Open plant as the usual full-width sheet rows. Water swaps the sheet to the care form on watering. Select mode and the table view don't have it.

A propagation that is still going shows how many days it has been going in its tile, on Today and on the Propagations list. With no photo, the tile holds the number in Count type and Deep Moss with "days" under it in small Muted Ink, in place of the glass icon. With a photo, the photo stays and a small "14d" label sits in its bottom left corner on a solid Leaf Tint patch, so any photo keeps it readable. It is the one number worth reading from arm's length, and keeping it inside the tile leaves the full width for the name and one line of meta on a phone. The meta line does not repeat it: on Today, a propagation with nothing noted since it started says "no notes yet" instead of "last seen" with the same number.

### Plant Table
The third view on the plant list, for comparing plants column by column. A Surface panel with a 1px Border and 0.75rem corners, no shadow, that scrolls sideways when the columns are wider than the screen. On a wide screen the list page takes the whole width beside the menu (`page-full` in app.css) in every view, so the table is read across the space beside the filter column. Rows separate by 1px Border hairlines. Headings are Label type in Muted Ink, each a button that sorts by its column, and the sorted heading turns Deep Moss and shows a small stroked chevron, up for ascending and down for descending. The Name column stays pinned to the left edge with a hairline on its right, so a row is still readable after scrolling. It holds a 2rem thumbnail, the name in Bricolage at weight 600 and the favourite star. Rows tint Leaf Tint under the pointer and when selected, the same fill a selected plant card takes. Genus and species are italic, dates and numbers use tabular figures, and cells stay on one line, except tags, which wrap.

### Spreadsheet Import
The import page at `/plants/import` goes in steps: choose a CSV file or paste cells, match the columns, check the plants, and a result. The choose step is a short sentence, a primary "Choose a CSV file" button over a hidden file input, and a text area for pasted cells under an outline button.

A column is one row of a bordered block divided by hairlines, like the Settings rows: the heading in Bricolage at weight 600, up to two sample values under it in small Muted Ink (or "Empty"), and a select on the right that says what the column becomes. When the dates in the file could be read either way, a segmented control titled "Dates in this file" asks "Day first" or "Month first", each with a small line showing how 03/04 reads. A plant is a row of the same block: a checkbox, the name in Bricolage at weight 600 with the botanical name under it when there is a nickname, and a meta line in small Muted Ink with the row number and the facts (room, date, last watered, fed and repotted). "Looks like one you have" is in Deep Moss, a reason a row can't be added is in Alert and its checkbox is disabled, and anything in the row that couldn't be read is a small Muted Ink line. Rows that look like a plant already here start unticked.

On a phone the columns and the plants take turns, each ending with the pinned button bar. On a wide screen the page takes the whole width beside the menu, like the plant table: the columns (about 24rem) and the plants sit side by side, the plant rows flow into columns at least 20rem wide as separate bordered rows, the way the Plants list does, and the plants change as a match changes, with the Add button pinned at the bottom of the plants. Adding swaps the buttons for the slim progress bar, with "Adding 120 of 500" under it. The result has the count in Title type, what was made in small Muted Ink, the rows that weren't added with the reason under each, and Undo as an outline button beside the primary "Go to Plants".

### Add Photos
The page at `/add-photos`, where photos waiting on the device (shared from Android's share menu, or chosen from the gallery) are sent to a plant or propagation. With nothing waiting it is an Empty State: a sentence, a primary "Choose from gallery" button over a hidden file input, and a small Muted Ink line about the share menu with a link to Help.

With photos waiting it opens with a Label heading ("3 photos waiting") and a grid of square tiles at 0.5rem radius, 5.5rem or wider. They use the ticking look of the time-lapse row: a ticked tile has a Potting Green edge and a tick, an unticked one is faded with a dashed edge, and all start ticked. "Choose more" is an outline button and Discard is an Alert coloured link that asks first, in a danger confirm card, and says the originals are still in the gallery.

"Where do they go?" is a Label over a search field, outline "New plant" and "New propagation" buttons, and the plants in the collection and propagations still going in one list sorted by name. A row is the List Row with a Muted Ink "Plant" or "Propagation" line, and the chosen one takes the selected card look (Leaf Tint fill, Potting Green edge). The primary "Add 3 photos" sits in the pinned Save bar on a phone (`--pa-nav-bottom`, safe area padded), disabled until something is ticked and chosen, with errors in an Alert under it. After adding, a line says where they went with a link, and when none are left the page says "All sorted" with links to the plant and Today.

On a wide screen the page takes the 72rem column in two: the photos on the left and the destinations at 22 to 30rem on the right. The Add button is not pinned. It sits in the destinations column under the search and the New buttons, above the list it acts on.

### Experiment Group
Batches in an experiment close up into one bordered block divided by hairlines, so mediums can be compared line by line. Each row carries a bar on a shared scale, where the longest batch fills the width: solid Potting Green for the days it took to root, a dashed outline up to today for a batch still going, and no bar for a batch that finished without rooting. The bars grow in once on load, and not at all with reduced motion.

### Stage Badge
A propagation's stage in a Leaf Tint badge, led by three small ticks filled up to the stage: one for Started, two for Rooting, three for Rooted, and none for Failed. On a propagation page the stage picker reads as a path the same way: stages already passed keep a Leaf Tint fill, the current one is filled green. When a propagation has no photo, its page tile shows the day count instead of an icon.

### Problem
Something wrong with a plant that is still being watched. Its badge is neutral: Ink on Surface with a 1px Border edge, the same shape as the other badges, led by a small stroked wilting leaf, a leaf on a stem that bends over. It is never red, because red is for pests and overdue, and it is not Clay or Leaf Tint either. The word is "Problem".

A trend is a small stroked arrow with its word: Better is an arrow up in Deep Moss, About the same is a flat line in Muted Ink, and Worse is an arrow down in Alert. Worse is the only red.

A problem's page leads with what was seen as the title in Title type. Under it the days since it started are a big number in Count type and Deep Moss with "days" under it in small Muted Ink, the way a propagation shows them. A closed problem shows "Over after 23 days: got better" in its place. Under that is a row of trend marks, one per update that has a trend, oldest to newest from the left at 1.5rem each, wrapping on a narrow screen. The app never says what to do: the earlier problems of the same kind show what the person did and how it ended, and nothing else.

### Inputs and Fields
- **Style:** Surface background on a Border hairline. The background is deliberately the card colour rather than the page colour, so fields do not look disabled.
- **Focus:** border shifts to Potting Green, plus the focus ring.
- **Placeholder:** Muted Ink at 0.8 opacity.
- Radio groups appear as a segmented control of equal-width buttons, used for filters and for propagation stage. Each segment is at least 44px tall. The picked one looks like a picked chip: Leaf Tint with Deep Moss text and a Potting Green edge, so solid green is left for the main button on a screen. The stage picker on a propagation is the exception: it reads as a path, so the current stage is solid green and the ones already passed keep a Leaf Tint fill.
- Text buttons and links that sit in a line of text, like "Select" or "End quarantine", keep their look but get a tap area at least 44px tall.

### Tick Button
The button at the end of a row that marks it done, on Today's rows and on the Shopping list. A 2.75rem square at 0.75rem radius, Surface with a 1px Border edge that turns Potting Green on hover and focus. On Today it holds a stroked check in Deep Moss. On the Shopping list the box is empty until it is ticked, then it fills with Potting Green with a white check, and the name goes to Muted Ink at weight 400.

Where the whole card is the button, as on the treatment checklist, the box is only a mark: a 1.75rem square at 0.5rem radius on the right of the card, with the same 1px edge. A ticked card takes Leaf Tint and a Potting Green edge, like a plant watered on Water plants. Tick buttons are never round, since circles are kept for icon-only buttons.

### Navigation
Five fixed destinations in a bottom bar on a phone: Today, Plants, Propagate, Rooms and More. A stroked icon over a 0.75rem Bricolage label, Muted Ink at rest, Deep Moss and weight 600 while the page is under that tab. The active icon also sits on a Leaf Tint pill, so where you are shows before you read the label.

The header is sticky and holds the app icon at 28px beside the wordmark, set in Bricolage 800 at 1.375rem and 88% width in Deep Moss. The wordmark links to Today. The magnifier for Search sits on the right, in the Leaf Tint circle while Search is open, and it is the only thing in the header. Settings is a row on the More page. Rooms and More stand in the bar because rooms are the other half of a collection, and More is every page the app has, so nothing is more than two taps away. Many people never have pests, so Pests is not a tab: it is a row under Care on a wide screen and a tile on More on a phone, and both have a small Alert badge when cases or problems are open. A sync problem is a small Alert dot with a Surface ring, which sits on Settings in the side menu and on the corner of the More icon on a phone.

On a wide screen the same rows stand in a menu down the left side: the wordmark at the top, then the Search field with its `/` key, then Today, Plants, Propagate and Rooms, then the groups Care, Collection, Supplies and Look up under a small muted heading, and Help and Settings at the bottom, where the sync dot moves with Settings. More is left out there, since the groups take its place. Open pest cases and problems show as a number in a small Alert badge, at the end of the Pests row, and on a phone on the corner of More. A row is 2.25rem tall at 0.6rem radius, and 2.75rem where the pointer is a finger, so the whole menu fits a 950px window without scrolling and still scrolls when it doesn't. The page you are on fills its row with Leaf Tint and sets the label in Deep Moss at 600, the row version of the active tab's pill. Hovering a row warms it to Paper. Sheets open there as a dialog in the middle, 32rem wide and rounded on every side, rising in slightly instead of sliding up from the bottom edge.

Within a detail page, tabs are a simple underline strip in Bricolage: Muted Ink at rest, Deep Moss with a 2px Potting Green underline when active.

### Pot Photo
A pot with a photo shows it wherever the pot is named, so an outer pot can be told from the ones like it. Pots stay out of the List Row: a pot has no page of its own, and most nursery pots never get a photo. A pot without one simply shows no tile, with no placeholder.

- On the Pots page, a 3rem tile at 0.6rem radius starts the size row, on Clay Soft while it loads, since a pot is the clay colour's own subject. The row opens a sheet, and the sheet's cover is the photo, opening the full-screen viewer, where the shown one is chosen, framed or deleted.
- On a plant page, a 1.75rem tile sits in the line of text before the pot's name, with a tap area that reaches 44px. It opens the viewer to look only: the viewer drops its action bar when the page gives it no actions.
- In the pot picker, pots with a photo are a grid of square tiles, 5.5rem or wider at 0.75rem radius, with the photo at 0.5rem radius on Clay Soft and the name under it in two lines at most. A picked tile takes the picked chip's Leaf Tint and a 2px Potting Green edge. Pots without a photo stay chips in the row under the grid, between None and New pot.

The Pots page lists one kind at a time under a segmented control (Nursery, Outer, On its own) that keeps to 26rem on a wide screen, because nursery and outer pots are used for different things and are never looked through together.

### Settings Row
A whole-row link to a page one level down, used on Settings and Supplies. The name in Bricolage 600, a line under it in small Muted Ink that says what is there now ("6 pots, 2 free", "Last backup 3 days ago") or, when there is nothing yet, what the thing is for, and a chevron on the right. On Supplies a stroked icon on a 2.5rem Leaf Tint tile leads the row. Rows in a group close up into one bordered block divided by hairlines, like the Help page, and a row fills with Leaf Tint on hover or focus instead of taking a green border. A row whose line reports a problem, like a failed sync, sets that line in Alert.

This is how depth stays out of the way: Settings and Supplies are short lists of these rows, and everything with more than one control lives on the page behind a row. A setting that is a single switch or choice, like the theme, sits on Settings itself, since a page for it would only add a tap.

### Timeline Entry
One record on a plant or propagation history. Each entry opens with its kind set in Label, with a small stroked icon beside it: a sprout for Added, a pencil for Note, a camera for Photo, swap arrows for Updated, scissors for Propagated. Entries someone wrote take Deep Moss and entries the app recorded itself stay Muted Ink, so a long history can be scanned for the human notes without reading every line. Entries group under a date heading set in Label, and photos attach as a grid of square tiles at 0.5rem radius.

This replaced a 3px coloured bar down the left edge. The bar was flagged as a generic interface tell, and it was also redundant: the label already named the entry in words, and the bar had two colours for five kinds. The icon carries the same at-a-glance signal at a fraction of the visual weight, and it uses the icon system the rest of the app already follows.

### Measurements
Height, width, leaves, root length and the kinds a person adds, written down with a note or photos. In the note sheet, under the text and the date, "Measure" is a link-style button with a chevron that turns when it opens, like Details on a plant page. It is closed by default. Open, it shows a hint in Meta and a grid of small number fields, at least 9rem wide, so two across on a phone, each with its label in Muted Ink above and the unit after it (cm or inches for a length, nothing for a count). "Add a kind" is a link under the grid and opens a short form in place, under a hairline: a name, a Length or Count choice as picked chips, and a small primary "Add kind". The kind is saved at once and gets a field of its own. Nothing is required: empty fields are skipped, and Save only waits for something, a note, photos or a number. A number that is wrong is told in Alert under the fields, the way the sheet tells its other errors. Correcting an entry shows the same fields with its values in them.

On the history, an entry with measurements has one more line under its text, in Meta and Muted Ink, with the phrases joined by a middle dot: "34 cm tall · 7 leaves · Nodes 3". Measurements typed with no note and no photo are an entry of their own, Measured, with a stroked ruler icon in Label type and Muted Ink like the other lines the app writes, and no text of its own: the Meta line is all it has. A value is shown in the unit chosen in Settings, to one decimal.

Your own kinds are managed on Settings, Measurements, a row next to Kinds of care that follows its page: a list of names with a line in Muted Ink for Length or Count and how many measurements use it, and a sheet to add, rename and remove. A kind stays a length or a count once made, since changing it would change what the measurements already taken mean. Removing says the measurements keep their name.

### Growth Curve
Once a kind has three measurements, the profile column of a plant or propagation page gets a Growth block, directly after the detail cards and outside the fold, so on a phone it sits right under the Details link and on a wide screen under the open details, with 1.75rem above it. What belongs at the very bottom of the column (the copy hint and Delete) comes after it, behind the same fold as the details. A plant potted up from a propagation also draws the propagation's measurements up to the day it was potted up, joined into the same curves. It opens with the Label heading "Growth". Each curve is a row with the kind's name in Caption and Muted Ink on the left and the latest value on the right, big in the display face (Count type, Deep Moss), over a LineChart. Curves are stacked at 1.25rem, built-in kinds first and then your own by name. A propagation counts its x axis in days from the start, like its photos, and a plant shows short dates.

The LineChart takes points (a day, a value and what they stand for), a formatter for the values and one for the days, a description for screen readers and a callback for a tapped point, so it knows nothing about growth and room light and climate can use it later. It is plain SVG at three times as wide as it is tall: a 2px Potting Green line with round joins, a ring on each point (Surface fill and Potting Green edge, the last one filled green), a Border hairline for the baseline and nothing else, with no gridlines, no fill under the line and no shadow. The smallest and largest value are named at the left in Micro and Muted Ink, the first and last day under it in the same, and nothing in between. A flat line runs through the middle with one value named. The points are spread by day, so a gap in measuring shows as a gap. Each point is a real button with a 44px tap area, keyboard focusable, named with its value and day. In a growth curve a tap scrolls to the entry in the history and marks it with the Leaf Tint fill that fades out, the same as a result opened from Search. Both themes come from the existing tokens.

### Shelf Photo
A photo of a room or spot with a dot on each plant, at `/shelf` (on the More page, in Search, and a quiet link under the Plants filters when a room or spot is picked) and `/shelf/{id}`. The list groups the photos by place under a Label heading with the place's whole name ("Living room / On top of the PC"), or "Place removed" for photos whose place is gone, last. Under each heading the photos are tiles in columns, cropped to fill at 0.5rem radius, with the day and the number of plants marked under each in Meta. Add a photo is the round add button on a phone and a labelled button beside the title on a wide screen, and opens a sheet that asks for the place first.

On a photo's page the place is the title and the day sits under it in Meta. On a phone a landscape photo is about 65dvh tall and scrolls sideways, so a crowded shelf is big enough to tap, and a portrait one fits the column. From 64rem the page takes the whole width beside the menu and the whole photo shows, as large as fits and at most 80dvh tall, with a column of 16 to 22rem beside it for the Mark plants button and the list of what is marked.

- **Dot:** a 1.1rem circle with a Surface fill and a 2px Potting Green ring, centred on the mark, inside a button with a 44px tap area. It sits on a photo in either theme, so its fill and ring are the light values on purpose and do not follow dark mode. A plant that has left the collection (died, given away, sold, or a cutting that is finished) is 55% opaque with a dashed Muted Ink ring and still opens. A dot being pointed at, from a plant's history, has a 3px ring and its label open.
- **Label:** a small Surface block with a 1px Border and 0.5rem radius beside the dot, flipping to the other side in the right half of the photo and away from the top and bottom edges. It has the name, cut off at 11rem, and Open, which goes to the plant. While marking it has Remove instead, with no confirm since a mark is quick to make again. Tapping elsewhere closes it. Show names puts every name on the photo at once, without the link.
- **Marking:** Mark plants is a primary button in a bar fixed above the navigation on a phone, using `--pa-nav-bottom` and `--pa-nav-side` and the Safe Area Rule, and in the side column on a wide screen. While marking, the bar says "Tap a plant in the photo" beside Done, and the photo has a Potting Green outline. A tap shows a dashed ring where it landed and opens a sheet with a search field and the plants and cuttings to pick from: those in the place first, then those marked in the last photo of it, then the rest by name. Picking saves the mark and closes the sheet, and closing it any other way removes the ring. A dot is moved by removing it and marking the plant again.
- **List:** one bordered block divided by hairlines like the Settings rows, a thumbnail, the name, and for a faded plant its status in Meta. A plant marked twice is one row. Delete photo is a link-style button in Alert at the bottom, and it asks first, saying the marks go with it and the plants aren't affected.
- **On a history:** an entry in Muted Ink with the camera icon, "In a shelf photo", the place's name and one 6rem tile of the photo cropped around the plant (zoomed 2.5 times). It opens the photo at that plant's dot. It is read from the marks, not saved as an entry, so it can't be edited or deleted there, and it is left out of the viewer, the cover, the day count and the activity.

### Before You Got It
The history a plant or cutting had before it was given away, shown under its own history on the page of the friend who kept it. A divider starts it: "Before you got it" in Label type with a 1px Border hairline filling the rest of the line. Under it the giver's name for the plant is a heading in Title type, and then the items group by day, newest first, in the same entries as the own history. A milestone reads like an entry the app recorded, in Muted Ink with the sprout, a note takes the pencil and Deep Moss, and photos take the camera. Nothing in it can be changed: no time, no edit and no delete, and its photos can be framed or made the cover but not deleted in the viewer. Their own history starts above it with an Arrived entry, a stroked gift, so the two never run together.

### Dark Surfaces
The photo viewer, the camera and Photo compare are dark in both themes, because photos read best on black and the controls sit on the photos. They ignore the theme and write their colours out: `#0b0f0c` behind everything, `#f1f4f1` for text and controls, `#b8c2bb` for the muted line (a count, a date), `#1a221d` behind a tile that is loading, and the dark values of the green accent (`#5fb883` for fills and edges, `#86d1a4` for text and the 2px focus outline, `#0f1a13` on a green fill). A control that sits on a photo, like a round button, a pill or an arrow, is on black at 35 to 55% opacity, so it reads on any picture. These are the only places with a pure black, and only as see-through.

### Camera View
Stikling's own full-screen camera, opened by the round Same angle button next to Photo. It is one of the Dark Surfaces above. The picture fills the space with `object-fit: contain`, and the ghost, a copy of an earlier photo, lies in the same box at 10 to 70 percent opacity and never takes a tap. A round close button with a stroked X sits at the top left. Everything else is in the bottom third on a phone: a sideways strip of the earlier photos (3rem tiles at 0.5rem radius, the shown one with a 1px Potting Green edge, hidden when there is only one), a row with the Ghost toggle and the strength slider, and the shutter, a 4.5rem round button with a stroked ring and a solid centre. From 64rem the controls move to a column about 20rem wide beside the picture, with the shutter at the bottom of it. When the camera can't start, a plain line says why under the picture, with Try again as a primary button when access was refused and the normal picker as an outline one. Motion is limited to short colour changes and drops out with reduced motion.

### Photo Compare
Two photos of the same plant or propagation, full screen, on a Dark Surface. A top bar has the count in the muted line and a round close button. In Side by side the two photos sit next to each other, or one over the other when the screen is upright, 0.3rem apart. In Slider one lies over the other, with a 2px light line to drag and a 2.75rem round handle with a 2px light ring on see-through black. Each photo has its date in a pill in its bottom corner. In Slider the pills are buttons that pick which photo the strip changes, and the picked one gets a green edge. Under the stage are a strip of 3rem tiles at 0.5rem radius to pick that half's photo, the current one with a 1px green edge, and the Side by side or Slider switch, whose picked button is an edge in green, not a fill. On a computer, arrows on see-through black at the sides move through the photos. Nothing is saved.

### Photo Marks
Circles and arrows drawn on a photo, in the viewer and on the share card. They are records of their own, so the photo is never changed. The colours are written out, as in the other Dark Surfaces. A line is `#f1f4f1` at 2.5px with round caps, on a see-through black edge of 5.5px, and it stays that wide at any photo size. A circle is round whatever the photo's shape, its radius the distance between its two points on the screen. An arrow has a filled head about 10px long in the same two layers. The label is a pill on black at 60% with `#f1f4f1` text in Meta, cut off with an ellipsis at 11rem. It sits under a circle, centred, and at an arrow's tail on the side away from the tip, and moves to stay inside the photo.

The marks lie on an overlay that sits exactly on the drawn photo, which is letterboxed, and follows resizes. Looking, they are picture only and never take a tap, so the previous and next buttons stay free. When the current photo has marks, a pill in the bottom right corner of the stage, on black at 55%, reads Hide marks, and Show marks while they are hidden. It has a 44px tap area and is not remembered: closing the viewer shows them again, and moving between photos keeps it.

Mark up in the action row, an outline button after Frame and Compare, replaces the stage and the row with marking mode. The photo fills the stage, with `touch-action: none` so the page does not scroll, and under it comes a hint in the muted colour, then a row with a Circle and Arrow switch, whose picked button has a green edge and no fill as in Photo Compare, and a primary Done on the right with `#5fb883` fill and `#0f1a13` text. A drag draws the picked shape, with the first point where the finger went down, and shows it while dragging. A tap on empty photo adds a ready-made one, a circle with a radius of 8% of the shorter side or an arrow 18% of it long, and while a mark is picked a tap only lets go of it. A new mark is picked straight away. The picked mark has two handles, 12px round dots with `#f1f4f1` fill and a 2px `#5fb883` ring inside a 44px tap area. The row under the photo then holds the label field, an outline Remove and Done. The field is not focused by itself, so a phone's keyboard does not jump up, and when it is focused the viewer shrinks to what is above the keyboard. Marks can be focused with the keyboard with a 2px `#86d1a4` outline. Arrow keys move the picked mark, Delete removes it, and Escape lets go of it, then leaves marking. Motion is limited to short colour changes.

### Tour Card
The card for the guided tour (Show me around), rendered once in the layout so it stays on whatever page is open. Surface with a 1px Border, 0.75rem corners, 1rem padding and the Anchored bar shadow, since it overlaps the page. Inside: "2 of 5" in Label type, the title in Title type, the text in Body, then a row with Skip tour as a link-style button on the left and Back (link style, not on the first step) and Next (primary) on the right. The closing card has no count, a few links, an outline Remove it button for the example, Add a plant and Import a spreadsheet, and Back and Done as links.

On a phone it is fixed just above the bottom navigation, and on a plant or propagation page above the Photo, Note and Care bar, so those stay in reach. From 64rem it sits in the bottom right corner, 22rem wide and 2rem from the edges. While the tour is on the content gets extra bottom padding so the card never hides the end of a page. It rises in once when the tour starts, and between steps only the text fades; with reduced motion nothing moves.

The part of the page a step is about gets a 2px Potting Green outline with a 3px offset and its own corner radius, no animation (`tour-mark`, set by `wwwroot/js/tour.js` on the first visible element with a matching `data-tour`). The Photo, Note and Care bar is outlined on its inside, since it reaches the screen edges on a phone.

### Empty State
Centred Muted Ink text on Surface inside a dashed Border at 0.75rem radius, with 2.5rem of vertical padding. Used for "nothing matches" and for empty sections.

An empty state never just says there is nothing. It says why the space is empty and what to do next, with a button when there is one thing to do: add the first one, clear the search and filters, or go and add what this depends on first. When the screen is about something with a name a newcomer may not know, like a feed or a propagation, it says what that is in half a sentence.

The first-run version, on Today, Plants and Propagations when there is nothing at all yet, is louder on purpose: Leaf Tint with a green dashed edge, a stroked drawing at 5.5rem (a sprout in a clay pot, or a cutting rooting in a glass), a Bricolage heading in Deep Moss, and the sentences and buttons under it, with a small link to the Help page at the bottom. The one on Today says what the app is for and that nothing leaves the device. The Propagations one says in plain words what a propagation is, because that is the first question a new person asked.

### Received Page
What opens from a share link to keep a plant's history, at `/received/{token}`. A compact preview comes first: the cover as the page hero, the name, a meta line of counts ("14 photos · 3 notes"), a strip of up to six square tiles at 0.5rem radius whose last tile is darkened with "+N" in Bricolage 600 when there are more, and the milestones as plain rows divided by hairlines. The tiles are for looking, so they do nothing when tapped. Under it comes a short form in the usual fieldset card, and one primary button. While the photos copy the button is replaced by a slim Potting Green bar on a Leaf Tint track, 0.4rem tall, with the progress in small Muted Ink under it. A link that can't be used is an Empty State with the reason and one next step. The front page's intro is skipped for this link: the app icon shows at once with "Opening Stikling" and the same bar as the intro's.

### Share Card
The picture a plant or propagation turns into when someone shares it, drawn on a canvas in `wwwroot/js/sharecard.js` and handed to the phone's share menu or saved. It is the one surface that leaves the app, so it is always light whatever theme the app is in, and it uses the light colours from this file. It comes in three sizes, square, 4:5 and 9:16, 1080 wide.

With a photo, the photo fills the top edge to edge, cropped around its saved frame, and nothing is drawn over it, unless With marks is on in the sheet, which draws the marks made on the photo (see Photo Marks): a line of 6px on a 12px see-through black edge, an arrow head of about 26px, and labels as a black pill at 60% with 28px text, all kept inside the photo. The time-lapse and the link never have them. Under it a Surface band holds the name in Bricolage 700, the genus and species in italic Muted Ink (the cultivar upright in quotes), the line in the system font, and `stikling.app` small in Bricolage 600 Muted Ink in the bottom right corner. In 9:16 the band ends at four fifths of the height, above where Stories and TikTok put their own buttons, and Paper fills the rest.

Without a photo, the card is built around one number in Bricolage 800 at the condensed width, with its words under it ("days to root") and the name and line below a hairline. A propagation sits on Leaf Tint with the number in Deep Moss, and a plant sits on Clay Soft with the number in Clay, the same split as the thumbnails. A card with no number shows the stroked glass or sprout in its place. The words are written from what the app keeps and say nothing it doesn't know.

The sheet that makes it is the usual one: the card as a preview, then Size, Photo, Name and What it says, which the person can change, then Share and Save image.

With three or more photos the sheet also offers a time-lapse, an MP4 made in `wwwroot/js/timelapse.js` from the same card layout. Each photo shows with its date and day count in the pill, in the order they were taken, and fades into the next over a fifth of a second at most, the pill with it. The preview plays on a loop, and with reduced motion it shows the first frame and waits for a Play button. The row of photos becomes a row of toggles: a photo that is in the video has a Potting Green edge and a tick, and one that is left out is faded with a dashed edge. Making the video shows a slim Potting Green progress bar with a Cancel button, and Share video and Save video take the place of Make video when it is done.

### Away on Today
While a stretch of away or quiet time is on, Today drops everything that asks for something and puts one block under the counts line. A small Muted Ink line says "You're away" or "Quiet time", then the days to go as a Headline-sized line in Bricolage and Deep Moss. Under it a slim pill track in Leaf Tint runs from the first day to the day back, filled with Potting Green up to today, with a 2px Ink marker standing on today. For an away stretch with a visiting plant-sitter, each visit is a small dot with a Surface fill and a 2px Potting Green ring, sitting on the track. A quiet stretch never has dots. The first day sits under the left end, the day back under the right, and "Dots are the sitter's visits" in the middle only when there are dots. Beneath, one sentence in body type, then I'm back as the primary button, Change as an outline button, and for an away stretch a plain Sitter sheet link pushed to the right. The whole block sits above a Border hairline, not in a card, so the page below it reads as the same page. The bar is one image to a screen reader, with the dates, the day and the visits in its label.

A week before an away stretch the same Leaf Tint strip the backup reminder uses says so, with an outline Sitter sheet button.

On the day back, a panel awaiting a decision opens Today: a 1px Potting Green edge on Surface at the 0.75rem corner. "Welcome back" is in Bricolage at the Count size, a Muted Ink lead line under it, and then numbered rows divided by hairlines. The number is Bricolage in Deep Moss, then the 2.75rem thumbnail, the name and one meta line, then the tick button used on Today's rows (see Tick Button). A pest's name in the meta line is Alert and nothing else on the row is. The panel ends with a hairline, a primary Go round these and a text link, Done with this list, pushed to the right. The words overdue and water are never used on it, apart from a cutting that is in water.

### Anniversary on Today
One row under A year ago, not a card and not a to-do. The heading is a Headline-sized line like the other sections ("3 plants have an anniversary", or "Monstera has an anniversary" for one). Under it the plants run on one line in Muted Ink, separated by middle dots, each name a link at weight 600 followed by its years ("Monstera, 2 years"). After five it says "and 3 more" in plain text. Dismiss is a text button at the left edge. There are no icons, no confetti and no count: it never adds to the number on the app icon.

### Moment Card
The short card straight after logging a first root, seedling, leaf or new leaf, or a cutting's first potting up, under the hero of the plant or propagation page. Leaf Tint at the 0.75rem corner with no border, the small stroked leaf in Potting Green at the left, the title in Bricolage 600 at 1.1875rem and one line in Muted Ink under it. Share is an outline small button and Close a small text link. It has `role="status"`. The leaf rises 0.4rem and settles once in 0.4s, and with reduced motion it stays still. It is page state, so it is gone on reload, and a newer one replaces it.

### Sitter Sheet
The page for whoever waters the plants while someone is away, at `/sitter-sheet`. Above it sit the options, in the usual form controls and chips, with Print or save as PDF as the primary button and Share as text as an outline one, in the bottom bar on a phone and next to the title on a wide screen. The sheet itself is paper: always white, with the light-theme ink, Border and Leaf Tint written as the light values on the element, so the preview and the print look the same in dark mode, and `print-color-adjust: exact` keeps the tints on the page. A print hides the app's header, menu and banners and sets A4 with a 12mm margin.

The head is the title in Bricolage over a 2px Ink rule, with one Muted Ink line for the dates, the counts and the visits. Under it sit the general note in italic and the Before you water box on Leaf Tint at the 0.6rem corner, which is always printed. It says to check first (the meter, or a finger in the soil), and only after that, under If it needs water, how to water. Plant cards are bordered at 0.75rem with the photo on the left and `break-inside: avoid`; a visit is a 1.5px Ink square with a 0.25rem corner, and in Plant labels a visit the plant isn't checked on is Muted Ink with a dotted square. Plant labels keeps the cards on the first page with their visit boxes. Visits first lists what to check on each visit, and Chart is a table of plants against visits with a dot where no check is needed; both put the cards on a page of their own. Rooms are small upper case Muted Ink headings with a hairline, and plants with no place come last under Elsewhere. Notes only for the person at home, like the plants that are due before leaving, are Leaf Tint strips above the sheet and are never printed.

### A Plant's Story
The page for giving a plant away with its story, or for keeping it, at `/plants/{id}/story`, opened from the plant's More menu. Choices come first: a few words from you, a checkbox per part, and folded sections to pick photos (tiles with a round tick, dimmed when left out) and notes. On a wide screen they sit in a column beside the page. The page itself is paper like the Sitter Sheet, always white with the light-theme ink. It has no tints and says everything with black type, sizes and rules, so a black and white printer loses nothing: the name in Bricolage over a 2px Ink rule, each part under a small heading with a 1px Ink rule, photos square in rows of three (one gets the width, two or four sit in rows of two) with the date under each, and notes with the date in a column beside them. A print hides the choices and sets A4 with a 12mm margin. What a plant cost and who plants went to never go on it.

### Experiment Result
An experiment's result as one picture, from Share at the end of an experiment's heading on the Propagations list, drawn by `wwwroot/js/experimentcard.js` on top of the share card's own pieces. It follows the Share Card's rules: always light, 1080 wide, the same three sizes, the footer's `stikling.app`, and in 9:16 everything that is read stays above four fifths of the height. The sheet is the swap list's, with the picture as a preview, the same Size choice (and the same remembered size), and Share and Save. On Surface it has the kicker small, upper case and Muted Ink ("How many rooted", "How many sprouted" for seeds, with "so far" while a batch is going), the experiment's name in Bricolage 700 on up to two lines, then one row for each medium divided by hairlines. A row has a rounded square photo on the left, the medium's name in Bricolage 700, the result in Muted Ink ("4 of 4, 21 days", or "0 of 4"), and under them a Potting Green pill bar on a shared scale where the longest average fills the width, as in the experiment list. A medium with no rooted batch has no bar. A medium without a photo is a Leaf Tint square with the stroked glass. The rows grow with the size, up to 5 on a square, 7 on 4:5 and 8 on 9:16, and "and 2 more" in Muted Ink closes a longer list. Names that are too wide are cut with an ellipsis.

### Your Year
The year's share cards as a deck, at `/year`, drawn by `wwwroot/js/yearcards.js` on top of the share card's own pieces. The cards follow every rule of the Share Card: always light, 1080 wide, the same three sizes, the footer's `stikling.app`, and in 9:16 everything that is read stays above four fifths of the height. A card is one of five kinds. The title has a photo above and the year's name in the band with up to three numbers under it, or Leaf Tint with the same centred when there is no photo. A number card is the share card without a photo: the kicker small, upper case and Muted Ink at the top, the number in Bricolage 800 at the condensed width, its words under it, a hairline and the line. Plants sit on Clay Soft with the number in Clay and propagations on Leaf Tint in Deep Moss. A photo card puts the kicker in the band above the name. The grown card is the before and after layout. The collage fills the top edge to edge with the photos, 3 by 3 on a square and 3 by 4 on the other two, a few pixels apart as in the before and after card, with the band under it. A photo that isn't on the device is painted in the card's colour with the stroked sprout or glass.

The page is a stage in Leaf Tint that runs to the screen edges on a phone, like the detail hero, and takes the 0.9rem radius from 48rem. The card in front is as large as fits, about 60% of the screen's height in 9:16, and behind it two plain Surface shapes on a 1px Border peek out to the right at 8% and 16% of its width, so it reads as a pile. They have no shadow, and with one card left there are none. A round chevron button on each side moves through the deck, hidden at the ends, and so do the arrow keys and a swipe along the stage, which still leaves vertical scrolling alone. The front card slides out and the next comes in over about 200ms, and with reduced motion it simply switches. Under the stage a row of dots, a Potting Green pill for the current card and Border dots for the rest, sits over "3 of 8" in Muted Ink.

Leave out and Share sit side by side under the count, and "Share all 6" under them in Bricolage 600 and Deep Moss, which becomes "Save all 6" on a browser that can't share several files at once. A card that is left out stays where it is, faded to 45% with a dashed Muted Ink edge, since a Border one is lost on the stage, and a small "Left out" label, and its button reads Put back. Nothing about it is saved. On the collage, a tap on a photo swaps it for the next one that isn't on the card, so a line under the count says so.

Plants that died that year are never on a card. They are listed under the deck as "Lost this year", a Label heading with a muted line saying so, in one bordered block divided by hairlines: the name as a link, the day, and the cause in the person's own words.

On Today, from 1 December to 15 January, the title card in 9:16 sits in a small 5.5rem tile with a 1px Border and 0.5rem radius, with its numbers written out beside it, an outline button to the page and a small link to hide it for the season. The rest of the year there is only a muted, centred "Your year so far" link at the bottom.

### Plant Dictionary
The built-in names, browsed by the groups people know. The front page is a search box, then the nine groups (aroids, prayer plants, begonias, carnivorous plants, cacti, succulents, orchids, bromeliads and other houseplants) as Settings rows closed up in one bordered block, each with its own simple stroked icon on a Leaf Tint tile and a line of counts with "you have 7" at the end when the person has some. Under them the families are plain rows in a bordered block, with the name in Bricolage 600 and the counts in Muted Ink. On a wide screen the group rows and the family rows each flow into columns at least 20rem wide, divided by hairlines. Typing replaces both with the groups, families and names that match.

A group or family page is a list of genus rows, A to Z, with the genus in the system font at weight 600 in italic, since Bricolage has no italic. The line under it is Muted Ink: the everyday name, the family, and how many species and cultivars. What the person has of a genus is a small Deep Moss mark at the end of the row, so a long line never cuts it off. A list of more than 40 genera gets the letter strip down the side, as on the plant list, and on a wide screen the page takes the whole width beside the menu and the rows flow into columns like the Plants list.

A genus, species or cultivar page has the shape of a plant page. On a wide screen the left column, 16 to 22rem, holds the name, the facts (family and group as links, counts, where a species grows wild with the first six areas and a button for the rest, old names), the two buttons Add as plant and Add to wishlist, and a You have card with the plants, cuttings and wishes of it. The right column holds the species, cultivars and old names. On a phone the two buttons sit in a bar fixed above the navigation, like Photo, Note and Care on a plant page. The species rows are one fixed height, drawn a screenful at a time since a genus like Begonia has about two thousand. On a wide screen a genus or species page takes the whole width beside the menu, and the species and cultivar rows flow into as many columns at least 20rem wide as fit, still drawn a screenful of rows at a time (`VirtualGrid`). Each has the full name in italic, the everyday name, and where it grows wild cut short to two areas and how many more. An old genus name has only a Leaf Tint note saying what it is part of now, and its old species names.

The Dictionary is a row in the Look up group of the menu on a wide screen, beside Guides. It has no tab of its own, since the bottom bar has no room, so on a phone the page is reached from More, Search and the Collection page.

### Find the Name and About This Species
Two sheets that bring in what a service outside the app knows, and never change anything without a tap. Find the name opens from a camera button joined to the end of the name search on the plant and propagation forms (44px tall like the field), and from a "Find the name from a photo" link with a stroked icon under the name of a plant or propagation whose name is missing or unsure. The sheet has Take a photo and Choose a photo as the usual sheet rows, and the photos already on the form as tiles to pick. Up to five suggestions come back as the name search's own result rows: the everyday name over the botanical name in italic and how good the match is. Picking one fills the name fields. The service's credit is a Meta line at the bottom.

About this species is a link row under Details on a plant page and on a dictionary entry, across both columns like the dictionary link. Its sheet has a short text in Body at a slightly roomier line height, a few facts as a details list, and the credits in small Muted Ink with underlined links. Nothing in either is saved on the device.

### Guides
Built-in how-tos, like taking a cutting or mixing soil, and the care of each plant group. The list at `/guides` is on the More page, in Search and a link on Help, and groups the guides as Settings rows under Label headings. A plant or a page a guide is about links to it with a small 0.875rem link led by a stroked book, with a 44px tap area.

A guide reads in a column of its own, 44rem at most, also on a wide screen. A lead line in Body at 1.0625rem opens it, and a Leaf Tint note at 0.6rem radius can say where it applies. Headings are Title type. Steps are numbered in Bricolage 700 in Deep Moss with the step in Body, and ingredients sit in one bordered block divided by hairlines, each name at weight 600 with what it does under it in small Muted Ink. When there are several ways of doing it, a phone shows a segmented switch and one way at a time; from 64rem the ways sit side by side as Surface cards with a 1px Border, at least 20rem wide, and four sit in two rows of two. Photos are never wider than their file or taller than 32rem, at 0.75rem radius, with their credit in small Muted Ink. Sources close the guide in a small list.

### Pages on Other Sites
A short list of links to pages on other sites, kept beside the guides and not instead of them. On a plant, a dictionary genus and a pest case the links sit under the guide link, in the same 0.875rem size with a 44px tap area, but led by a stroked outward arrow instead of the book, so a link that leaves the app never looks like one that stays. Each link is the page's title followed by the site in small Muted Ink, and in Danish a page in English says "på engelsk" after the site. The title underlines on hover. Every one opens in a new tab and says so to a screen reader.

On `/guides` they close the page under an "On other sites" heading, grouped by Label headings as Settings rows with the outside arrow on the right, each with a line under the title that says what the page offers and the site under that. The list stays short, and a topic with no good page gets no link, so there are no empty placeholders.

### What Could It Be?
Opened from Something's wrong on a plant, it lists the likely causes for the signs that were picked. The facts the app already knows come first under a Label, each a line with a checkbox to untick it, the whole line the tap area. The causes follow as flat Surface cards with a 1px Border at 0.75rem radius, the likeliest first. The order says how likely, so no colour, bar or number grades them. A cause's name is in Bricolage 600 at the Name size, what to look at is a short list under a small upper case label, and where it comes from is in Meta. It only reads what the app knows about the plant, and saves nothing.

### The Week Ahead
At `/week`, from The week ahead in Today's heading, with Going away? beside the page's own heading when you can edit. From 72rem the seven days from today sit side by side in seven fixed columns, one per day, also days with nothing on them, which say Nothing; under that the days stack, and empty days are left out. Today's column folds under a "Today · N" summary with a chevron, closed by default, when it has more than six rows. Each day has its name as a heading and an outline button to mark the whole day as done, which asks first in a sheet with a checkbox per plant. Under it the rows are compact: thumbnail and name, with one quiet line cut by an ellipsis. A day while away says so in a muted line.

### Stock and the Shopping List
Stock, at `/stock` from a row on Supplies, lists each supply in rows divided by hairlines: the name at weight 600, a badge when it is running low or out, and a muted line under it. The form for a supply picks its kind, unit and level as chips. The badges are neutral outlines, like Problem: Running low is a Muted Ink edge and text, Out is an Ink edge and text. Neither is ever red, since red is for pests and overdue.

The Shopping list, linked from Stock, starts with a field and a button to add a thing. Each thing is a row divided by hairlines, with the Tick Button on the left, the name at weight 600 and a muted line under it. Ticking it off can open a sheet to write down what was paid.

### Compare Lists
At `/compare`, from Swap and the Wishlist. A friend's public page address, or a list they pasted, goes in a text box of up to 36rem. While their page is fetched, a slim Potting Green bar runs on a Leaf Tint track, 0.25rem tall, and with reduced motion it stands still. The result has the title of their page (or "Their list") as the title and counts in Muted Ink under it, then two lists under Labels, For you and For them, side by side from 64rem. Each row is a List Row whose name wraps, and the line that says what can be spared or is marked up for swap is in Deep Moss at weight 600. The rest of their list is a folding section with a Label as its summary, open when nothing matches. The reply sits next to the title on a wide screen and in a bar above the navigation on a phone, with the Anchored bar shadow, `--pa-nav-bottom` and `--pa-nav-side`. Nothing about the friend is stored.

### Public Collection Page
The settings for the page the server draws, at `/settings/public-page` from a row on Settings. Each group is a section under a Label. The address is the point of the page, so it is set in Bricolage 600 at 1.35rem and can be selected by hand. Before the page is turned on, a Leaf Tint note at 0.75rem radius says what being public means. The three layouts are cards to pick from, three across from 40rem: Surface with a 1px Border, and the picked one in Leaf Tint with a 2px Potting Green edge, like a picked pot. Switches and selects have a 44px tap area.

The page that chooses what shows, at `/settings/public-page/plants` or `cuttings`, is one bordered block divided by hairlines like the Settings rows: a thumbnail, the name in Bricolage 600 and a muted line, and a switch on the right. A plant that is hidden says so in Ink, so it stands out from the muted lines. A plant's photos are 5rem tiles at 0.5rem radius: a shown one has a 2px Potting Green edge and a small green tick, and a hidden one has a dashed edge and fades to 35%.

### Room Page
At `/rooms/{id}`, for every room and spot, one column the width of the page (`page-full`): the name with a few buttons, then the plants under the spot they stand in, then the setup folded into one row at the end. It is opened from the room's name on the Rooms page, from Location on a plant or cutting and from About on Plants when a room is picked. The markup keeps this order on a phone, and the row of buttons wraps under the name there.

- **Head:** the h1 with the place's own name, and on the same line at the right, wrapping under it on a phone, Go round (primary, only when something stands there and it isn't from before a move), Map (outline, the room's map) and the dots (outline, "More about" the place, which opens the menu below). Under the h1 one quiet meta line: "3 plants, 1 propagation", led by the room's name as a link for a spot. The line about a room from before a move, with Use this room again, stays right under it.
- **Photos:** the newest shelf photo of the place (and of its spots, for a room) first, then up to five more, as one row of square tiles at 0.5rem radius that each link to the photo. All photos is a link-style button under them, shown with more than six. With no photo this place is left out, since Add a photo is in the menu.
- **Plants by spot:** for a room, first the plants and cuttings that stand in the room itself under "In the room" (only when the room has spots), then one group per spot in the order the spots are kept in, the spot's name as a Section label heading that links to the spot's page. Each group is the same `item-list list-grid` of Plant Cards, with no line for where the plant stands since the heading says it, followed by the Propagation Cards. A group shows its first six and then a link-style Show all with the count. A spot with nothing in it keeps its heading and one quiet line, "Nothing here yet". A spot's own page is one list without headings.
- **Empty:** a place with nothing in it and no spots shows the Empty State that says how to put something there, and a room offers the outline Add a spot button that opens the menu on that row.
- **About the room:** the page closes with one whole-row button in the Settings Row style, About the room (About the spot for a spot), with a quiet summary on the right of the parts that have something set, like "Note, Light, Windows", or every part in Muted Ink while none is, and a chevron that turns over. It folds out a block capped at 48rem: the note, Light and climate, the windows, the grow lights and the light check, then the outdoors and frost free switches. Closed by default, with `aria-expanded` and `aria-controls`.
- **The note:** a Label heading, then the text in Body with its line breaks and a link-style Edit. Editing swaps the text for a 4 row textarea with Save and Cancel in place, no sheet. With no note there is a link-style Add a note and a hint in Muted Ink saying what to write.
- **Light and climate:** a Label heading and then three tiles in one row: Light, Temperature and Humidity. A tile is Surface with a 1px Border and the radius of a card, with the measure's name in Label type, the latest value large in Bricolage 700 in Deep Moss (the size of the growth curve's), and the day in small Muted Ink, with the time after it on the light tile when the reading has one. The light tile adds "Looks like bright indirect light" in the same small Muted Ink, a rough guess from the lux and nothing more. A measure with no reading says "No reading". A spot with no reading of its own shows its room's, and the tile says "The room's" in small Muted Ink. Under the tiles is one line chart, the same as the growth curve's, for the measure picked on a segmented switch above it; the switch is only there when two or more measures have the three readings a curve needs, and the first one starts chosen. Tapping a point opens that reading in the Reading sheet. Last come two link-style buttons in a row: Add a reading, and All readings (only once the place has a reading of its own). With no reading at all there are no tiles and no chart, only a hint in Muted Ink about what a reading is for and the Add a reading link.
- **Switches:** outdoors and, in an outdoors place, frost free, with outdoors disabled on a spot in an outdoor room.
- **The menu:** a Sheet titled with the place's name, its rows one thing to do with the place in the plant page's Sheet Action style, each with a line under it. For an editor: Rename (which asks before it puts two places with the same name together), Add a photo, Add a spot on a room, Round order, History, Show in Plants, Print a catalogue on a room, I lost track of the watering, Add a room on a room, and Remove the room or spot while it is empty. Someone who can't edit gets History, Show in Plants and Print a catalogue.
- **Back:** the link goes to what the page was opened from: the plant or cutting, the Plants list, else up to the room, or to the Rooms page for a room.

### Room Map
At `/rooms/{id}/map`, opened with Map at the top of a room's or spot's page and with Show on map on a plant's. From a spot it opens zoomed in on that spot, and from a plant with the plant's card open too. The drawing is the point of the page. On a phone it runs out to the edges of the screen, 45dvh tall (17 to 30rem), with the card and the list under it. From 64rem it fills what is left of the window and stays in place, with the bar, the card and the list in the column beside it. Under the title one quiet line in Muted Ink says when the layout is a guess, with a link-style Arrange next to it.

- **The drawing:** an SVG that `wwwroot/js/homemap.js` makes and moves. It has three views: 3D, Flat from above and Wall, which faces one wall at a time. In 3D the two walls at the back stand up and the two in front are left out, so a spot on a wall in front is faint, with dashed lines down to the floor. Zooming in on a spot fades the rest of the room. At most 12 plants are drawn on a spot, with a Leaf Tint pill counting the rest. The plants are simple drawings in five greens in a Clay pot and don't show which plant it is, so the names do that. All colours are `--map-*` variables in `RoomDrawing.razor.css`, set again for dark mode and for more contrast. The drawing glides between views in 0.65s, and jumps with reduced motion. It is hidden from screen readers, since the list does all it does.
- **The bar:** the segmented choice of view and Turn, which is called Next wall in Wall. Zoomed in, Whole room comes between them and Turn shrinks to its arrow. On a phone it sits above the navigation like the other action bars.
- **The list:** under What stands where, one Surface block divided by hairlines with a row per spot, its plants counted in Muted Ink. The open row is Leaf Tint and has its plants under it as rows with a 2.75rem thumbnail. Elsewhere in the room comes last, for plants on no spot.
- **The card:** the plant that is picked, on Surface with a 1px Potting Green border: its thumbnail, its name as on a plant card, the spot in Muted Ink, then the primary Open plant and, when more plants stand there, an outline button back to all on the spot. Focus moves to the name.
- **Cuttings:** drawn about three quarters of a plant's size with the same tap area: a clear tumbler with a water line, a stem and two leaves; a low clear box with a domed lid and three sprouts; a small see-through nursery pot with one sprout. Never Clay, since Clay means a plant in a pot. From above they are a ring, a rounded square and a small ring with a leaf.
- **Colours:** a small label, Colours, with a segmented control beside it, above the drawing on a phone and under the bar on a wide screen: None (the drawing as it is), Last watered, Light and Pests. Last watered colours the leaves in three blues (`--pa-map-water-1` to `3`), and not logged is an outline only. Light colours the spots from dark to yellow (`--pa-map-light-1` to `4`), and a spot with no reading keeps its colour with a dashed edge; a small stroked lamp marks a grow light. Pests colours leaves Alert where the pest was seen, with a bug in an Alert circle, and Border grey elsewhere; a solid Alert ring on Alert Soft is one to check, a thin Border ring with a tick one checked, a dashed Alert ring one in a case. Zoomed in, each thing has a small tag with its days or lux, and it shows in the higher contrast setting too. The key sits under the drawing as text with a swatch, and the list says the same in words. Colours fade in 150ms and change at once with reduced motion.
- **Moving:** Move on the card turns it into the move panel, outlined in Potting Green: "Where does ... go?", a hint, a full-width outline button for each spot in the order of the list, "In the room, on no spot" and "Another room" (a sheet with the room picker), with where it stands now said as Here now instead of a button, and Cancel. In the drawing every other spot gets a Potting Green edge and the one it stands on a dashed Deep Moss edge. The message after a move has Undo, and Show it there when it went to another room.
- **Arrange:** at `/rooms/{id}/map/edit`. Chips pick the room or one of its spots, and under them a card has what can be set for it. On a phone the drawing stays at the top, 32dvh tall, so it shows each change as it is made. A spot on a wall is drawn facing that wall, which is outlined in Potting Green. Save and Cancel are in the form bar.
- **The map of the home:** at `/map`, every room as a floor with a 0.3 m edge all round, so nothing hides the room behind it. An outdoor room is deck boards with no edge. Furniture is plain boxes in the room map's colours, drawn at a third of its real height so the home reads as a low model and a shelf high on a wall stays over its own room, the `--map-` colours that now live in `app.css` so both drawings look the same. A spot shows at most 5 plants, then a "+N" count. Room names lie over the middle of each floor with an outline in the page's colour, and are cut with "…" when too long. The room you came from has a Potting Green edge. When it was opened for a plant, its spot gets a green outline and the plant is drawn larger with a ring. Turn goes in quarters at once, without a glide.

### What Has Lived Here
At `/rooms-and-tags/history/{id}`, from History in the menu behind the dots on a room or spot's page. One row per plant that has been in that place, divided by hairlines: the plant's name as a link at weight 600 with a 44px tap area, and under it a line per stay with how it ended and the dates in small Muted Ink.

### Room Readings
At `/rooms/{id}/readings`, from All readings on the room page, laid out like What Has Lived Here. A primary-outline Add a reading button at the top, then one row per reading, newest first, divided by hairlines. A row is one button with a 44px tap area that opens the reading in the Reading sheet to correct it. It has the day (and the time when there is one) at weight 600, the values that are set under it joined with a middle dot, then in small Muted Ink the light guess and the window, and the note if there is one. With no readings there is an Empty State that says so, repeats the hint from the room page and has the primary Add a reading button.

The Reading sheet is the usual sheet. Under the place's name in Muted Ink come Date (today, not after today), Time (optional, filled with the time now for a new reading), Light, Temperature and Humidity as number fields with their unit after them, Which window with a list of the windows used before, and Note. Under Light a small Muted Ink line gives the guess while a number is typed. Save waits for one of the three values. Correcting shows the same fields with Remove as a link-style button on the right, which asks first in the line the other sheets use.

### Keyboard Shortcuts
For a computer: / for Search, N for a new plant, W for watering, Esc to close, the arrow keys to move along a list, and ? for a sheet that lists them all. The sheet is two columns, each key in a `kbd` with a 1px Border, 0.3rem radius and the body font at 0.875rem, then what it does. The side menu shows the hint beside Search and Help in the same style, and hides it on a device that only has a touchscreen, since it has no keys to press. A row the arrow keys land on gets the focus ring and scrolls clear of the header. Everything a key does is also on a button.

### Help Page
Questions and answers grouped by topic, each heading of a topic a Label over its questions. The questions of a heading close up into one bordered block divided by hairlines, and each folds open with a stroked chevron on the right that turns over when open. Questions are set in the system font at weight 600, because they are sentences, and every row, every button under an answer and every related question is at least a 44px target. A search marks the words it matched in Leaf Tint with Deep Moss text, and gives each result one quiet line with its topic and heading under the question. On the widest screens the answer moves into a reading pane, a Surface panel with a hairline border and the radius of a card, the question in Bricolage over an answer at a reading width of 46rem. The page is reached from More, the side menu, Search and the first-run empty states, so it is one tap away without competing with the app itself.

### Loading Page
On a first visit the front page stays in place until the reader chooses Open Stikling. Search engines and link previews read the same page. The wordmark, a Headline and a short introduction lead to the solid Potting Green Open Stikling button. Two phone screens in the current theme rise out of a Leaf Tint panel that cuts off their bottoms. On a wide screen the text and the screens sit side by side.

Below that first screen, for someone who arrived from a search or a post and wants to know more, the page goes on to say what the app does. On a wide screen the first screen leaves the next heading peeking out at the bottom, so it's clear there is more.

- **The life of one cutting**: the demo pothos cutting in four steps, drawn like timeline entries. Each has a stroked icon on a 2.5rem tile, a Bricolage name, the day in Label type and a sentence. The two steps where it's still a cutting are green, and the two where it has become a plant are Clay, so the Two Materials Rule tells the story. On a phone the steps run down the page joined by a hairline; on a wide screen they run across in four columns.
- **What else it keeps**: six features as rows closed up into one bordered block, like Settings rows, each with a stroked icon on a Leaf Tint tile. Two columns on a wide screen.
- **Questions**: six answers that fold open, styled like the Help page.
- A footer line with Help, Privacy and the source code.

On a wide screen the last two sections put their heading on the left and the content on the right. The section only uses what the app already has, with no new pictures, so it adds nothing to download before the app starts.

Choosing Open Stikling starts the download. A slim Potting Green progress bar and a note about the first download take the button's place. The page reserves room for them so the screens below stay put. Focus moves to the loading message, then to the app's heading when it opens.

The front page carries its own styles. Help, Privacy and the deletion page load the app's styles straight away and can be read without opening the app. Their top bar has the leaf and the Stikling wordmark in Deep Moss on the left. It links to the front page in the same language. On the right an outlined Open Stikling button opens the app in one tap, beside the link to the other language.

An installed app, a browser that has opened Stikling before and a page served by the service worker all start the app straight away. The icon fades in after a moment if the app is still loading. A first visit through a deep link or the Open Stikling link on a reading page goes straight to the app too, with the icon and download progress visible from the start.

The screens and the link preview picture (`img/preview.png`, 1200 by 630, in the same layout) show a demo pothos and its cutting, with photos from Wikimedia Commons under CC0. Nothing on them may suggest users, numbers or reviews the app doesn't have.

## Do's and Don'ts

### Do:
- **Do** use green for growth and actions, clay for plants in pots, and red for pests. Nothing else.
- **Do** keep neutrals warm. Every grey in this app has green in it.
- **Do** reach for Leaf Tint when a screen feels cold. Tonal surface is the intended route to warmth.
- **Do** define both themes at once. A new colour without a dark counterpart is unfinished.
- **Do** pad fixed bottom elements with `env(safe-area-inset-bottom)` and offset anything stacked above them.
- **Do** truncate to one line in list rows so row height never varies.
- **Do** set genus and species in italic.
- **Do** use Bricolage for what is read at a glance and the system font for sentences.
- **Do** draw icons as inline stroked SVG using `currentColor`.
- **Do** show counts, days and stages as exact values.

### Don't:
- **Don't** use neon gradients over black, glow shadows or frosted glass. This is the one confirmed rejection.
- **Don't** add a shadow to a resting surface. Use tone and a hairline.
- **Don't** introduce a third font family or a fourth hue.
- **Don't** fill a button or mark a state with clay. The favourite star is the one exception.
- **Don't** set small text in Potting Green, or fill a large area with Deep Moss.
- **Don't** use a pure grey anywhere.
- **Don't** let a fixed element cover the last row of a list; lists reserve 5rem at the end.
- **Don't** use filled icons or an icon font.
- **Don't** load Bricolage from a CDN. It is self-hosted so the app works with no signal.
