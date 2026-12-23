@db.table 'products'
@db.http.path '/api/products'
export interface Product {
    @meta.id
    @db.default.increment
    @meta.label 'No.'
    id: number.int

    @meta.label 'Name'
    @expect.minLength 2, 'Give at least two letters'
    @db.index.unique
    name: string.required

    @meta.label 'Price'
    price: decimal

    @meta.label 'Kind'
    kind: 'tea' | 'coffee' | 'other'

    @meta.label 'In stock'
    @expect.min 0
    stock: number.int
}
