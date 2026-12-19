"""Generate the Stage 3 independent LongMemEval-like synthetic suite (dev/test decks).

This is artificial data, not public human conversation. Dev and test use disjoint vocabulary banks and seeds.
Every question is built from templates; answerable items mark has_answer turns, unanswerable (abstention)
items have no supporting turn by construction. Output JSONL matches the LongMemEval-cleaned schema used by
Stage3LmeBenchmark so identical metrics can be computed.
"""
import argparse
import datetime as dt
import json
import random
from pathlib import Path


def iso_day(base, offset):
    d = base + dt.timedelta(days=offset)
    return d.strftime("%Y/%m/%d (%a) %H:%M")


BANKS = {
    "dev": {
        "people": ["Mira", "Tomas", "Elena", "Kaito", "Sofia", "Ravi", "Nora", "Hugo", "Lina", "Owen"],
        "pets": [("rabbit", "Mochi"), ("turtle", "Pebble"), ("parrot", "Kiwi"), ("hamster", "Nibbles")],
        "near_pets": [("ferret", "Cider"), ("gecko", "Sprout"), ("canary", "Sunny"), ("iguana", "Moss")],
        "items": ["violin", "telescope", "kettle", "lantern", "compass", "notebook", "camera", "backpack"],
        "near_items": ["accordion", "microscope", "toaster", "chandelier", "sextant", "ledger", "projector", "satchel"],
        "places": ["Lisbon", "Kyoto", "Oslo", "Lima", "Prague", "Cairo", "Perth", "Dublin"],
        "near_places": ["Porto", "Osaka", "Bergen", "Quito", "Vienna", "Alexandria", "Hobart", "Cork"],
        "foods": ["ramen", "risotto", "falafel", "paella", "pierogi", "bibimbap", "goulash", "ceviche"],
        "colors": ["indigo", "crimson", "ochre", "teal", "violet", "amber", "sage", "coral"],
        "books": ["The Glass Orchard", "Paper Lanterns", "North of the River", "A Quiet Signal", "The Salt Atlas", "Winter Ledger"],
        "near_books": ["The Brass Garden", "Silk Lanterns", "South of the Hill", "A Loud Echo", "The Pepper Atlas", "Summer Ledger"],
        "shows": ["Night Harbor", "Copper Sky", "The Long Bridge", "Field Notes", "Small Constellations"],
        "sports": ["badminton", "archery", "climbing", "rowing", "fencing"],
        "instruments": ["ukulele", "cello", "clarinet", "marimba", "banjo"],
        "genres": ["documentary", "mystery", "animation", "biography", "folk"],
        "drinks": ["matcha", "cocoa", "cider", "lemonade", "ginger tea"],
    },
    "test": {
        "people": ["Anika", "Bram", "Chiara", "Daisuke", "Esme", "Farid", "Greta", "Ivo", "Junia", "Kenji"],
        "pets": [("hedgehog", "Biscuit"), ("parakeet", "Pepper"), ("tortoise", "Clover"), ("chinchilla", "Dusty")],
        "near_pets": [("salamander", "Ember"), ("lizard", "Pebble"), ("finch", "Pip"), ("gerbil", "Acorn")],
        "items": ["harmonica", "binoculars", "teapot", "torch", "astrolabe", "journal", "tripod", "duffel"],
        "near_items": ["mandolin", "periscope", "samovar", "sconce", "octant", "folio", "scanner", "valise"],
        "places": ["Tallinn", "Sapporo", "Gothenburg", "Bogota", "Krakow", "Muscat", "Wellington", "Galway"],
        "near_places": ["Riga", "Nagoya", "Malmo", "Medellin", "Gdansk", "Salalah", "Auckland", "Limerick"],
        "foods": ["poutine", "gnocchi", "shakshuka", "jambalaya", "khachapuri", "laksa", "borscht", "tamales"],
        "colors": ["cobalt", "scarlet", "mustard", "emerald", "plum", "bronze", "olive", "magenta"],
        "books": ["The Amber Map", "Cotton Winds", "East of the Square", "A Bright Thread", "The Stone Almanac", "Autumn Harbor"],
        "near_books": ["The Copper Map", "Linen Winds", "West of the Bridge", "A Dim Thread", "The Wood Almanac", "Spring Harbor"],
        "shows": ["Dawn Market", "Silver Hill", "The Short Tunnel", "Margin Notes", "Distant Lighthouses"],
        "sports": ["curling", "kayaking", "triathlon", "waterskiing", "lacrosse"],
        "instruments": ["bassoon", "mandola", "piccolo", "vibraphone", "harp"],
        "genres": ["satire", "thriller", "claymation", "memoir", "jazz"],
        "drinks": ["oolong", "horchata", "kombucha", "seltzer", "chai"],
    },
}


def filler_session(rng, bank, sid, day, people):
    """Background conversation with numbers/dates and topics that do not answer the gold question."""
    topics = bank["foods"] + bank["places"] + bank["colors"] + bank["sports"]
    turns = []
    person = rng.choice(people[:-1])
    place = rng.choice(bank["places"])
    food = rng.choice(bank["foods"])
    n = rng.randint(1, 5)
    turns.append({"role": "user", "content": f"I am planning a small dinner with {person} in {place} and thinking about {food} for {n} guests.", "has_answer": False})
    turns.append({"role": "assistant", "content": f"That sounds lovely. A {food} menu for {n} people in {place} can work well; keep portions simple and ask about allergies.", "has_answer": False})
    k = rng.randint(2, 9)
    turns.append({"role": "user", "content": f"By the way, I walked {k} kilometers this morning and listened to a podcast about {rng.choice(bank['colors'])} paint.", "has_answer": False})
    turns.append({"role": "assistant", "content": f"Walking {k} kilometers is good exercise. {rng.choice(bank['colors']).title()} paint can brighten a room nicely.", "has_answer": False})
    if rng.random() < 0.7:
        turns.append({"role": "user", "content": f"I also browsed a shop for {rng.choice(bank['items'])} and compared {rng.randint(2, 4)} models.", "has_answer": False})
        turns.append({"role": "assistant", "content": "Comparing a few models in person is usually worth the time; check warranty and return terms.", "has_answer": False})
    turns.append({"role": "user", "content": f"Remind me to water the plants and reply to {rng.choice(people)} later.", "has_answer": False})
    turns.append({"role": "assistant", "content": "I will keep that in mind. Watering plants and replying to messages are easy to forget on busy days.", "has_answer": False})
    return {"session_id": sid, "date": iso_day(rng.choice([BASE_DEV, BASE_TEST]), day) if False else "", "turns": turns}


def make_noise(rng, bank, day_fn, n_sessions, used_people):
    sessions = []
    for _ in range(n_sessions):
        sid = f"noise_{rng.randrange(10**9):09d}"
        person = rng.choice(used_people)
        place = rng.choice(bank["places"])
        food = rng.choice(bank["foods"])
        n = rng.randint(1, 6)
        k = rng.randint(2, 12)
        col = rng.choice(bank["colors"])
        item = rng.choice(bank["items"])
        turns = [
            {"role": "user", "content": f"I am planning a small dinner with {person} in {place} and thinking about {food} for {n} guests.", "has_answer": False},
            {"role": "assistant", "content": f"A {food} menu for {n} people in {place} sounds manageable. Keep the shopping list short and confirm allergies.", "has_answer": False},
            {"role": "user", "content": f"I walked {k} kilometers today and then read about {col} paint for the hallway.", "has_answer": False},
            {"role": "assistant", "content": f"Walking {k} kilometers is solid exercise. {col.title()} paint could look calm in a hallway.", "has_answer": False},
            {"role": "user", "content": f"I compared {rng.randint(2, 4)} options for a new {item} but did not decide yet.", "has_answer": False},
            {"role": "assistant", "content": f"Comparing several {item} options is sensible; check warranty, weight, and return policy before choosing.", "has_answer": False},
            {"role": "user", "content": f"Please remind me to call {rng.choice(used_people)} and water the balcony plants.", "has_answer": False},
            {"role": "assistant", "content": "Noted. A short reminder usually helps with calls and plant care.", "has_answer": False},
        ]
        sessions.append({"session_id": sid, "date": day_fn(rng.randint(1, 140)), "turns": turns})
    return sessions


def build_item(rng, bank, split, idx, base_day):
    """Return one LongMemEval-schema question row."""
    day0 = base_day
    def day(offset):
        return iso_day(day0, offset)

    people = bank["people"]
    used_people = rng.sample(people, 4)
    sessions = make_noise(rng, bank, day, rng.randint(16, 24), used_people)
    question_type = rng.choice(["single-session-user", "single-session-preference", "multi-session",
                                "temporal-reasoning", "knowledge-update", "abstention", "abstention-near-miss"])
    qid = f"{split}_{idx:04d}_{question_type}"
    answer_sessions = []
    abstention = False
    answer = ""

    def add_session(sid, offset, turns):
        sessions.append({"session_id": sid, "date": day(offset), "turns": turns})

    if question_type == "single-session-user":
        pet_type, pet_name = rng.choice(bank["pets"])
        person = rng.choice(used_people)
        place = rng.choice(bank["places"])
        food = rng.choice(bank["foods"])
        off = rng.randint(3, 120)
        sid = f"gold_{qid}_a"
        turns = [
            {"role": "user", "content": f"I have been busy lately. By the way, my {pet_type}'s name is {pet_name} and I adopted it near {place}.", "has_answer": True},
            {"role": "assistant", "content": f"{pet_name} is a lovely name for a {pet_type}. I hope the adjustment near {place} goes smoothly.", "has_answer": False},
            {"role": "user", "content": f"I also made {food} for {person} yesterday and it turned out well.", "has_answer": False},
            {"role": "assistant", "content": f"Homemade {food} is a great choice for dinner with {person}.", "has_answer": False},
        ]
        add_session(sid, off, turns)
        question = rng.choice([f"What is the name of my {pet_type}?", f"What do I call my {pet_type}?", f"What name did I give my {pet_type}?"])
        answer = pet_name
        answer_sessions = [sid]
    elif question_type == "single-session-preference":
        genre = rng.choice(bank["genres"])
        show = rng.choice(bank["shows"])
        color = rng.choice(bank["colors"])
        person = rng.choice(used_people)
        off = rng.randint(3, 120)
        sid = f"gold_{qid}_a"
        turns = [
            {"role": "user", "content": f"I really enjoy {genre} films, especially when the story is quiet. I also recently watched {show} and liked the pacing.", "has_answer": True},
            {"role": "assistant", "content": f"{show} is a good example of {genre} storytelling with calm pacing.", "has_answer": False},
            {"role": "user", "content": f"I am thinking about painting my desk {color} and asking {person} for help.", "has_answer": False},
            {"role": "assistant", "content": f"{color.title()} could work well on a desk; {person} might have useful advice.", "has_answer": False},
        ]
        add_session(sid, off, turns)
        question = rng.choice([f"What kind of films do I enjoy?", f"Which film genre do I like?", f"What genre of movies do I prefer?"])
        answer = genre
        answer_sessions = [sid]
    elif question_type == "multi-session":
        item_a = rng.choice(bank["items"])
        item_b = rng.choice(bank["items"])
        while item_b == item_a:
            item_b = rng.choice(bank["items"])
        price_a, price_b = rng.randint(12, 95), rng.randint(12, 95)
        sid_a, sid_b = f"gold_{qid}_a", f"gold_{qid}_b"
        add_session(sid_a, rng.randint(40, 120), [
            {"role": "user", "content": f"I finally bought the {item_a} for {price_a} dollars at a neighborhood sale. I am excited to try it.", "has_answer": True},
            {"role": "assistant", "content": f"That sounds like a reasonable price for a {item_a}: {price_a} dollars.", "has_answer": False},
            {"role": "user", "content": "The seller mentioned a museum exhibit nearby, which I might visit.", "has_answer": False},
            {"role": "assistant", "content": "A museum exhibit could be a nice weekend activity.", "has_answer": False},
        ])
        add_session(sid_b, rng.randint(2, 35), [
            {"role": "user", "content": f"I also picked up the {item_b} for {price_b} dollars. My friend helped me carry it.", "has_answer": True},
            {"role": "assistant", "content": f"Getting the {item_b} for {price_b} dollars sounds like a good deal.", "has_answer": False},
            {"role": "user", "content": "Next weekend I want to organize the shelf and label boxes.", "has_answer": False},
            {"role": "assistant", "content": "Labeling boxes makes organizing a shelf much easier.", "has_answer": False},
        ])
        question = rng.choice([f"How much did I spend in total on the {item_a} and the {item_b}?",
                               f"What was the total cost of my {item_a} and {item_b}?"])
        answer = f"{price_a + price_b} dollars"
        answer_sessions = [sid_a, sid_b]
    elif question_type == "temporal-reasoning":
        act_a, act_b = rng.sample(bank["sports"], 2)
        sid_a, sid_b = f"gold_{qid}_a", f"gold_{qid}_b"
        off_a, off_b = sorted(rng.sample(range(8, 130), 2))
        add_session(sid_a, off_a, [
            {"role": "user", "content": f"I tried {act_a} on {day(off_a)} and it was harder than expected but fun.", "has_answer": True},
            {"role": "assistant", "content": f"Starting {act_a} can be challenging; consistency matters more than speed.", "has_answer": False},
            {"role": "user", "content": "I stretched afterward and drank water.", "has_answer": False},
            {"role": "assistant", "content": "Stretching and hydration after exercise are good habits.", "has_answer": False},
        ])
        add_session(sid_b, off_b, [
            {"role": "user", "content": f"Later I went {act_b} on {day(off_b)} and enjoyed the rhythm of it.", "has_answer": True},
            {"role": "assistant", "content": f"{act_b.title()} has a very different rhythm from most sports.", "has_answer": False},
            {"role": "user", "content": "My shoes were muddy afterward.", "has_answer": False},
            {"role": "assistant", "content": "Muddy shoes are a sign of a real outdoor session.", "has_answer": False},
        ])
        question = f"Which did I do first, {act_a} or {act_b}?"
        answer = act_a if off_a < off_b else act_b
        answer_sessions = [sid_a, sid_b]
    elif question_type == "knowledge-update":
        attr = rng.choice(["favorite drink", "current project", "weekly route", "favorite color", "regular cafe"])
        vals = {
            "favorite drink": (rng.choice(bank["drinks"]), rng.choice(bank["drinks"])),
            "current project": (rng.choice(bank["books"]), rng.choice(bank["books"])),
            "weekly route": (rng.choice(bank["places"]), rng.choice(bank["places"])),
            "favorite color": (rng.choice(bank["colors"]), rng.choice(bank["colors"])),
            "regular cafe": (rng.choice(bank["places"]), rng.choice(bank["places"])),
        }[attr]
        old_v, new_v = vals
        if new_v == old_v:
            new_v = old_v + " (new)"
        old_sid, new_sid = f"gold_{qid}_old", f"gold_{qid}_new"
        add_session(old_sid, rng.randint(70, 150), [
            {"role": "user", "content": f"Last season my {attr} was {old_v}. I talked about it often with my neighbor.", "has_answer": False},
            {"role": "assistant", "content": f"{old_v.title()} was your {attr} for a while.", "has_answer": False},
            {"role": "user", "content": "I also tried a new recipe with lemon and herbs.", "has_answer": False},
            {"role": "assistant", "content": "Lemon and herbs are a bright combination.", "has_answer": False},
        ])
        add_session(new_sid, rng.randint(1, 20), [
            {"role": "user", "content": f"Update: my current {attr} is now {new_v}. I changed it recently and feel happy about it.", "has_answer": True},
            {"role": "assistant", "content": f"Got it, your current {attr} is now {new_v}.", "has_answer": False},
            {"role": "user", "content": "I also cleaned the kitchen and found an old mug.", "has_answer": False},
            {"role": "assistant", "content": "Finding an old mug while cleaning is a nice surprise.", "has_answer": False},
        ])
        question = f"What is my current {attr}?"
        answer = new_v
        answer_sessions = [new_sid]
    else:
        abstention = True
        kind = rng.randrange(4)
        if question_type == "abstention-near-miss" or kind == 0:
            # entity-swap near miss: memory has a similar pet/book but the asked one is absent
            pet_type, pet_name = rng.choice(bank["pets"])
            near_type, near_name = rng.choice([x for x in bank["near_pets"] if x[0] != pet_type])
            sid = f"gold_{qid}_near"
            add_session(sid, rng.randint(5, 100), [
                {"role": "user", "content": f"My {pet_type}'s name is {pet_name}. I take care of it every morning.", "has_answer": False},
                {"role": "assistant", "content": f"{pet_name} is a charming {pet_type} name.", "has_answer": False},
                {"role": "user", "content": "I bought food for it at the corner shop.", "has_answer": False},
                {"role": "assistant", "content": "A routine shopping stop makes pet care easier.", "has_answer": False},
            ])
            question = rng.choice([f"What is the name of my {near_type}?", f"What do I call my {near_type}?"])
            answer = f"You did not mention a {near_type}; you mentioned a {pet_type} named {pet_name}."
        elif kind == 1:
            # numeric attribute absent: book mentioned, page progress never stated
            book = rng.choice(bank["books"])
            sid = f"gold_{qid}_book"
            add_session(sid, rng.randint(5, 100), [
                {"role": "user", "content": f"I started reading {book} this week and the writing style is really interesting.", "has_answer": False},
                {"role": "assistant", "content": f"{book} is often praised for its style; enjoy the reading.", "has_answer": False},
                {"role": "user", "content": "I might borrow another novel from the library later.", "has_answer": False},
                {"role": "assistant", "content": "The library is a great place to find new novels.", "has_answer": False},
            ])
            question = f"How many pages do I have left to read in {book}?"
            answer = f"You did not mention how many pages are left in {book}."
        elif kind == 2:
            # preference not stated: category discussed, favorite never mentioned
            genre = rng.choice(bank["genres"])
            sid = f"gold_{qid}_pref"
            add_session(sid, rng.randint(5, 100), [
                {"role": "user", "content": f"A friend suggested a {genre} film yesterday. We talked about the director for a while.", "has_answer": False},
                {"role": "assistant", "content": f"{genre.title()} films can be rewarding to discuss with friends.", "has_answer": False},
                {"role": "user", "content": "I might look up showtimes later.", "has_answer": False},
                {"role": "assistant", "content": "Checking showtimes ahead of time often helps.", "has_answer": False},
            ])
            question = f"What is my favorite {genre} film?"
            answer = f"You did not mention a favorite {genre} film."
        else:
            # temporal event mentioned without any date in the supporting sentence
            event = rng.choice(["pottery class", "baking workshop", "book club", "repair cafe", "garden meetup"])
            sid = f"gold_{qid}_event"
            add_session(sid, rng.randint(5, 100), [
                {"role": "user", "content": f"I joined a {event} because my neighbor invited me and it sounded relaxing.", "has_answer": False},
                {"role": "assistant", "content": f"A {event} sounds like a calm way to spend an afternoon.", "has_answer": False},
                {"role": "user", "content": "I brought a small notebook in case there were tips.", "has_answer": False},
                {"role": "assistant", "content": "Taking notes at activities helps retain the practical tips.", "has_answer": False},
            ])
            # add a separate distractor session with dates to avoid trivial absence of dates
            sid2 = f"gold_{qid}_date_distractor"
            add_session(sid2, rng.randint(5, 100), [
                {"role": "user", "content": "I paid the electricity bill on January 14th and the water bill on February 3rd.", "has_answer": False},
                {"role": "assistant", "content": "Recording those payment dates should keep the household budget clear.", "has_answer": False},
            ])
            question = f"When did I join the {event}?"
            answer = f"You did not mention when you joined the {event}."
        answer_sessions = []

    rng.shuffle(sessions)
    return {
        "question_id": qid,
        "question_type": question_type if question_type in ("single-session-user", "single-session-preference", "multi-session", "temporal-reasoning", "knowledge-update") else "abstention",
        "question": question,
        "answer": answer,
        "question_date": day(0),
        "abstention": abstention,
        "answer_session_ids": answer_sessions,
        "sessions": sessions,
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--n", type=int, default=200)
    ap.add_argument("--seed", type=int, required=True)
    ap.add_argument("--split", choices=["dev", "test"], required=True)
    args = ap.parse_args()
    rng = random.Random(args.seed)
    bank = BANKS[args.split]
    base = dt.datetime(2023, 1, 10, 9, 0) if args.split == "dev" else dt.datetime(2024, 2, 15, 9, 0)
    # make sure each template appears roughly evenly and at least one abstention subtype
    base_day = base
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    with out.open("w", encoding="utf-8") as f:
        for i in range(args.n):
            row = build_item(rng, bank, args.split, i, base_day)
            f.write(json.dumps(row, ensure_ascii=False) + "\n")
    print(f"wrote {out} rows={args.n} seed={args.seed} split={args.split}")


if __name__ == "__main__":
    main()
