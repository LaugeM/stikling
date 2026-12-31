# The light map

A free tool at `/light-map` that shows how far the light from a grow light reaches over a shelf, and how high to hang it. It is a page in the app, and the site also serves it as a plain page that works without the app. Nothing is stored. The map is kept in its link.

## Where the code is

The sums and the drawing are plain JavaScript in `src/Stikling.Web/wwwroot/js/cabinet/`, next to the [cabinet planner](cabinet.md), since the page has to work without .NET and the light has to follow a finger.

- `lightmap.js`: the lamps, the walls, where lamps sit, the light, the advice and the link. It has no browser in it, and `tests/js/cabinet-lightmap.test.mjs` tests it.
- `contours.js`: draws a grid of light as five flat bands with lines between them, and finds room for their names.
- `lightmap-view.js`: the drawing, the controls and the words. `mount` starts it in the element `LightMap.razor` made.
- `lightmap-picture.js`: the picture people can save. It is only fetched when someone saves one.
- `lightmap-page.js`: starts the map on the plain page.

`Pages/LightMap.razor` makes the page with all its text and is drawn once. After that the script owns it, and finds the parts by `data-part`. The text the script writes comes from `LightMap.resx` as JSON in `data-texts`, so there is no text in the script. `LightMap.razor.css` has the colours of the bands, and the script reads them from there.

## The light

Light is counted for the whole day, in mol on each square metre, because a weak lamp that is on for long can do the same as a strong one. The page never shows that number. It says too little, low, medium, bright or very bright, and that it is a rough guess.

The limits are 3, 6, 11 and 17 mol a day (`DAY_STARTS` in `light.js`), from [Iowa State University Extension](https://yardandgarden.extension.iastate.edu/how-to/growing-indoor-plants-under-supplemental-lights/important-considerations-providing-supplemental-light-indoor-plants), whose table is for plants under lamps. What suits each band is from the same place.

- **Over the shelf** the leaves face up.
- **At the side** the leaves have turned halfway to the lamp, as leaves do over time. A lamp on a wall shines straight out from it. One within 6 cm of a corner shines at the middle of the shelf. A wide lamp in a corner stands across it, with both ends on the shelf.
- **Walls** throw light back once, as if a weaker lamp stood behind them. The front of a cabinet is always counted as glass.
- **A reading** in lux makes the whole map stronger or weaker so it fits at the cross. The cross is only there after "I have measured", so it isn't in the way before it does something. The box for the reading is under the drawing, next to what the reading changed. How much stronger the lamp is than the sums is kept as `gives` when the reading is typed or the cross is moved, so moving the lamp afterwards changes the light at the cross. A reading far from what the lamp could give is not used, and the page says so.

### How close it is

`lightmap.js` works out a whole picture at a time with fewer points than `light.js`. The two were compared at 32 places on a shelf of 80 x 40 cm on 31 December 2026:

| Lamp | Average difference | Largest |
| --- | --- | --- |
| Bar over the shelf | 0.0% | 0.1% |
| Bar at the side | 3.2% | 10.8% |
| Panel over the shelf | 0.1% | 0.2% |
| Panel at the side | 0.2% | 0.6% |
| Bulb over the shelf | 0.4% | 1.1% |
| Bulb at the side | 0.3% | 1.0% |

[cabinet.md](cabinet.md) has how close `light.js` is to what the makers of real lamps say. It can be up to a third too low.

## The link

Everything after `#` is the map, in words that can be read: `lamp`, `watt`, `size` (width x depth), `up` (the height), `hours`, `at` (the places, `10x20_70x20`), `side`, `turned`, `around`, `lux`, `pin` and `gives` (how the reading compares with the sums). All lengths are in centimetres. The address changes while the map does, without filling up the browser's history. A link can come from anyone, so `tidyMap` pulls every number inside `LIMITS` and drops what it doesn't know. Keep old names working when the link changes, since people have sent them to each other.

## The plain page

`tools/static-pages/render.cs` renders the page with `Standalone` set, and `.github/scripts/prepare-pages.py` puts it at `/light-map` and `/da/light-map` with the script that runs it (`TOOLS`). Someone who already uses Stikling gets the app on the same address, and then `lightmap-page.js` does nothing. The links to the other languages take the map with them.

To try it, publish the app and make the pages as `deploy.yml` does, then serve the folder.
