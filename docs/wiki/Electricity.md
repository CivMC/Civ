# Electricity

CivMC now supports electricity networks, which require extensive logistics networks both on Main and Zorweth.
It introduces powered flight, oxygen bastions, automated rail cleaners, and can power factories instead of charcoal.

![Recipes summary](media/zorweth-recipes.png)

## Getting Started

Your should first begin by creating a Blast Furnace: it is required for all further refinement steps. It requires:
- 32 copper blocks
- 32 essence
- 24 aluminium ingots
- 48 iron blocks

It can later be upgraded to the **Zorweth Arc Furnace**, which runs all recipes twice as fast, and includes some
additional advanced recipes, but only works on Zorweth.

You will use this initially to produce Basic Frames, Lithium Ingots, and Electrodes.

Once you have enough lithium, you can create the Manufacturing Plant with:
- 64 aluminium ingots
- 32 lithium
- 48 essence
- 16 phantom membrane

With the Manufacturing Plant, you can make a Generator Chassis, which can be
combined with a Basic Frame from the Blast Furnace to make a Crude Oil Generator.

Both the Crude Oil Generator and Infused Fuel Generator require physical space behind the factory to build, so make
sure you leave a clear area! If you don't, the area required will be highlighted by red particles.

Once you have a network set up, you will want to progress to the Zorweth Arc Furnace, which allows you to manufacture 
the most advanced electricity components, and is twice as fast as the Blast Furnace.

## New Resources

## Lithium

Lithium drops with a low chance for natural clay. It is used in many recipes, but must first be smelted into ingot form
with an **aluminium ingot** and a **Filled Basic Oxygen Tank** in the **Blast Furnace**.

It can be found on both Zorweth and Main.

## Cryolite

Cryolite is found in veins underneath Zorweth's extensive pale forests. Not much is known about this rock, but it serves
as a useful catalyst in purified aluminium production, as well as producing infused fuel from crude oil.

## Setting up an electricity network

Once you have a Crude Oil Generator or Infused Fuel Generator, right click its blast furnace.

To start the generator, the blast furnace must be fueled, reinforced, connected to at least one pylon reinforced
to the same group, you need the UPDATE_ELECTRICITY permission, and the generator
must be in a positive oxygen environment (if on Zorweth)

Once those requirements are met, you can fill a generator with up to 2048 of its fuel, and click the green concrete to
start it. Both generator types consume 16 W during the 15-minute warm-up, then 4 W while idle.

Generators multiply the base energy per fuel item by 1.2 on Main and 1.6 on Zorweth. That gives you one-third more energy
per item on Zorweth. On both planets, infused fuel yields six times as much energy as crude oil:

| Fuel (per item) | Zorweth | Main |
|---|---:|---:|
| Crude Oil | 20.48 kJ | 15.36 kJ |
| Infused Fuel | 122.88 kJ | 92.16 kJ |

### Factories

Place a reinforced Electric Connector (which looks like a tripwire hook) on the side of a **Furnace** to connect it to a
pylon nearby that is reinforced to the same group.

The Zorweth Arc Furnace requires an electric connector to operate. All other factories can operate either on either
electricity or charcoal.

### Capacitors

Capacitors (represented by an observer) allow you to transfer up to 2.56 kW between two networks.
Each capacitor requires two Electric Connectors: one on the observer's red-dot side (output) and one on the opposite side (input).
Reinforce the input connector to the same group as the capacitor.
The output connector must be on a different group to the input.

Right-clicking capacitors will show information about the flow between networks, as well as the total amount of energy
transferred since it was placed. Capacitors cannot draw power from other capacitors, only from generators, and multiple
capacitors can be used to transfer more power between networks.

### Pylons

Pylons have a range of 12 blocks (so a 25x25x25 cube) and connect themselves to electric connectors,
hoverpack transmitters, rail cleaners, generators, and capacitors.
Each of those components only connect to one pylon at a time - you
cannot have electricity flow from a pylon -> connector -> another pylon. Pylons can chain with other pylons.

Right-clicking the pylon will show some basic information about the network if you have the VIEW_ELECTRICITY permission
on the group.

### Hoverpacks

Hoverpacks require a hoverpack transmitter within 24 blocks horizontally, and vertically have a much larger range.
They consume 3 kW on main, or 1.5 kW on Zorweth. Leaving the hoverpack transmitter's range will switch the hoverpack
to battery power for 2 seconds on main, or 4 seconds on Zorweth before disabling themselves.
They allow flight at 33% the speed of creative flight.

Hoverpacks require the USE_HOVERPACK permission on the group that the transmitter is on.

### Rail Cleaners

Rail cleaners will clean rails within 16 blocks (33x33x33 cube) using 20 W over 5 seconds, or 100 J per oxidation level.
Cleaning will trigger whenever a player rides over the rails.

### Oxygen bastion

Information about oxygen bastion can be found on the [Zorweth](./Zorweth.md) page.

### Lithium-Tipped Pickaxe

Lithium is a soft metal, but a new chemical annealing process with argon gas and netherite
allows it to break obsidian remarkably well...

Refilling an Advanced Oxygen Tank also produces 1 Argon Gas Canister. Two gas canisters, combined
with 8 lithium ingots and 1 netherite pickaxe in a Zorweth Arc Furnace, produces a Lithium-Tipped pickaxe with 600
durability. This mines obsidian about 20% faster than any other tool, and mines other blocks equivalent to a diamond
pickaxe.
