```atscript:no-line-numbers parts choose
@db.table 'products'
export interface Product {

  @meta.id
  @db.default.increment
  @ui.form.hidden
  id: number.int

  @meta.label 'Name'
  @expect.minLength 2
  name: string

  @meta.label 'Code'
  @expect.pattern '^[A-Z]{2}-[0-9]{3}$'
  code: string

  @meta.label 'Price'
  @db.amount.currency 'EUR'
  @db.column.precision 10, 2
  price: decimal

  @meta.label 'In stock'
  @expect.min 0
  stock: number.int
}
```
