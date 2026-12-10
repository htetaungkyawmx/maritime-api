`coastline.bin.gz` is the outline of the world's land, accurate to about 500 m.

It is made by `tools/build_coastline.py` from the npm package `@geo-maps/earth-lands-500m` 0.6.0.
The data is © OpenStreetMap contributors, under the [ODbL](https://opendatacommons.org/licenses/odbl/1.0/).
Commercial use is allowed, but the credit must stay visible, and this file must stay under the ODbL if it is passed on.

`ports.csv.gz` names ships' port calls: harbours and towns from [GeoNames](https://www.geonames.org/) for Denmark,
Singapore and Malaysia (CC BY 4.0: credit GeoNames), and every UN/LOCODE location with a port that has a position
([UNECE](https://unece.org/trade/uncefact/unlocode), free to use; packaged by the Datasets project). Made by
`tools/build_ports.py`, which says where to get each file. Harbour positions that lie inland are dropped when it is
read, as GeoNames' "Port of Skagen" is 10 km inland.
