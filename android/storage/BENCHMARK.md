# Benchmark with a large collection

It measures what a person waits for in the Android app: opening Today, the plant list, a plant, a propagation and search, going a round, logging care and receiving a first sync. The collection is made up, with 1,000 plants, 300 propagations, 15,000 care entries, 15,000 history entries and 5,000 photo records without images.

Run it from the `android` folder. It takes about a minute, and no test run or CI job starts it.

```sh
./gradlew -q :storage:benchmark
```

For each step it prints:

- **Lists** and **Records**: how many times the record store was asked for records, and how many it handed over. These are the same on every machine, so compare them first.
- **MB**: the memory allocated along the way, which follows how much JSON was read and decoded.
- **ms**: the median time on this computer. A phone is several times slower, and its flash and garbage collector behave differently. Use it to compare two versions on one machine, never as the time on a phone.

The last line is how much memory the decoded records take that Today, the rounds and the widget share.

The steps repeat what the screens do with the same code from `:core`. Drawing isn't part of it. The code is in `src/test/kotlin/app/stikling/storage/perf`.
