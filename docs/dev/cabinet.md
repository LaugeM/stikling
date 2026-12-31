# The plant cabinet planner

A free page at `/cabinet` where people design a greenhouse cabinet: the cabinet, its shelves, lamps, fans and plants, and whether each plant fits and gets enough light. Only the foundation is built so far. There is no page, nothing is stored and nothing in the app uses it yet.

## Where the code is

Everything is in `src/Stikling.Web/wwwroot/js/cabinet/`, as plain JavaScript without a browser, a server or C#:

- `model.js`: what a design is, and `tidyDesign`, which makes any design safe to use. It also works out where things are from what they are fastened to.
- `catalogue.js`: the kinds of shelves, walls and lamps the sums use, and how `wwwroot/data/cabinets.json` is read and checked.
- `light.js`: how much light reaches a leaf.
- `checks.js`: what is worth looking at in a design, as codes and numbers without text.
- `edit.js`: every change to a design, undo and redo.

The light map (`lightmap*.js` and `contours.js`) uses the same light in a tool of its own, see [light-map.md](light-map.md).

This is an exception to the rule that rules go in `Stikling.Core`. The planner has to work on a page that is opened from a link without loading the app, the light has to follow a finger while a lamp is dragged, and a drawing in 3D has to read the same design. The tests are `tests/js/cabinet-*.test.mjs`.

## A design

Sizes are in centimetres. `x` goes from the left, `y` from the front and `z` up, from the front left corner of the floor inside the cabinet. A drawing from the front, a drawing from above and a drawing in 3D all use the same numbers, so a new kind of drawing changes nothing in the design.

`tidyDesign` runs on every design that comes from outside, such as a link, a file or a newer version. It fills in what is missing and pulls impossible numbers back, and tidying twice changes nothing more. It keeps fields and kinds it doesn't know, so a design made in a newer version survives being opened and saved in an older one. `isNewer` tells the page to say so. Raise `VERSION` only when an older version would show a design wrong.

`edit.js` never changes the design it is given. Each change returns a new one, which is what undo keeps.

## The light

The number is PPFD, in µmol on each square metre each second. A lamp is a row of points that shine strongest straight ahead and half as strong at the edge of the beam. Walls throw light back once. Shelves stop some or all of it, and so do plants on a shelf the light has to pass.

It leaves out light thrown back more than once, plants on the same shelf shading each other, and what a lamp loses with age.

### How close it is

Compared on 31 December 2026 with what the makers of real lamps say, from the light the lamp gives in all and no other adjustment:

| Lamp | Where | Maker | Here |
| --- | --- | --- | --- |
| SANSI T8 15 W | 10 cm below | 216 | 207 |
| SANSI T8 15 W | 30 cm below | 84 | 55 |
| SANSI T8 25 W | 30 cm below | 120 | 87 |
| Spider Farmer SF2000 in a tent with mirror walls, 122 x 61 cm | Six points, 41 cm below | 371 to 959 | 8% lower on average, 22% at most |

It gives too little rather than too much, by up to about a third for a single bar. That is the safe way to be wrong for someone who wants to know whether a lamp is enough, but it can say that a plant gets too little when it is close. So:

- The page shows words (low, medium, bright, direct sun) and says that they are rough. It doesn't show PPFD as if it was measured.
- It asks people to measure at the leaves when they have the lamp.
- A lamp whose maker doesn't say how much light it gives is counted from its watts and marked with `guess`.

It hasn't been compared with a meter in a real cabinet. Do that before the page promises more.

### From numbers to words

The words use the same limits as `LightGuess` in Core, so a plant in the cabinet and a plant in a window are judged alike: medium from 200 foot-candles, bright from 500 and direct sun from 1,000. With 67 lux for each µmol from a white LED that is about 32, 80 and 161 PPFD.

Growers set the limits higher under lamps. The University of Minnesota gives 50 to 150 for low light, 150 to 250 for medium and 250 to 450 for high. That is why a plant is only said to get too much light when it is two steps above what it likes. One step above is ordinary under lamps.

## The numbers and where they are from

| Number | Value | From |
| --- | --- | --- |
| Light from white, mirror and wood walls | 80%, 84% and 30% | The middle of the ranges for white, mirror and light wood at [Engineering Toolbox](https://www.engineeringtoolbox.com/light-material-reflecting-factor-d_1842.html) |
| Light from glass | 8% | [Glass Properties](https://glassproperties.com/reflection/) |
| Hours of light in a day | A line when it is over 16 | [Iowa State University](https://yardandgarden.extension.iastate.edu/how-to/growing-indoor-plants-under-supplemental-lights/important-considerations-providing-supplemental-light-indoor-plants) |
| Light plants like under lamps | See above | [University of Minnesota](https://extension.umn.edu/planting-and-growing-guides/lighting-indoor-plants) |
| Light for each watt | 1.4 to 2 | A guess, near the bars and bulbs in the catalogue whose makers give both numbers |
| Other walls, and light through shelves | See `catalogue.js` | A guess |
| A pot with moist soil | 1 kg a litre | A guess on the safe side. Dry potting mix is about 0.4 to 0.7 kg a litre, and water comes on top |

Ordinary values without a source for the exact thing have `guess: true` in `catalogue.js`. When a source turns up, change the number, remove the mark and add it to the table.

### Reasons for the lines without a number

The text for these isn't written yet. Use these sources for the reason each line gives, and promise nothing they don't say:

- **Fix it to the wall:** all furniture with doors and shelves should be fastened to the wall ([Anchor It](https://www.anchorit.gov/)). The line shows for a cabinet that is over 60 cm high and more than twice as high as it is deep. Those two limits are a guess.
- **Moving air:** good air around the plants helps against leaf diseases ([Clemson](https://hgic.clemson.edu/factsheet/houseplant-diseases-disorders/), [Penn State](https://extension.psu.edu/pest-and-disease-problems-of-indoor-plants)). No source was found for how large a fan a cabinet needs, so the planner doesn't say.
- **Damp wood:** wood swells and shrinks with the air, and much more when it stays over 85% humidity ([The Wood Database](https://www.wood-database.com/wood-and-moisture/)).
- **Cords:** sockets should be at least 30 cm from water where possible, and extension cords aren't a lasting solution ([Electrical Safety First](https://www.electricalsafetyfirst.org.uk/safety-advice/home-and-people/garden/), [ESFI](https://www.esfi.org/extension-cord-safety-tips/)). No source was found for which IP rating a lamp in a cabinet needs.

## The catalogue

`wwwroot/data/cabinets.json` holds cabinets, lamps and plants. Each one has the pages its numbers are from in `sources` and the day they were read in `checked`. Addresses belong there and not in the JavaScript, where `GuardrailTests` takes them for services the browser talks to. `catalogueErrors` lists everything wrong with the file, and a test runs it.

To add something, open the maker's page and copy what it says. Leave out what it doesn't say:

- **Cabinets:** `outside` is from the maker. `inside` is `null` until someone has measured it, and the design then says that the inside isn't measured. `shelf.maxKg` is `null` when the maker gives no load. Leave out `shelf.count` when the page doesn't say how many shelves come with it. The design then starts without any.
- **Lamps:** `ppf` is the light the lamp gives in all, in µmol each second, and `null` when the maker doesn't give it. Lamps sold as 2 ft are down as 60 cm. The beam of the SANSI BR30 isn't on its page. The 105 degrees fit the light its maker gives at one foot.
- **Plants:** the sizes are from North Carolina State University, which gives a range. For plants that stand by themselves it is the largest, so there is room to grow. For plants that climb or hang it is the smallest, since they are cut to fit. `likes` is the light the page says the plant prefers indoors, and `null` when it only describes a garden. Plants that are larger than a cabinet are left out.

Names of cabinets and lamps are only used to say which one it is. There are no logos, and the page has to say that Stikling isn't connected to the makers.
