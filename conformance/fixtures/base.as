@test.note 'base'
export interface Entity {
    @meta.id
    @meta.label 'Key'
    id: number.int
    @test.note 'created', 1
    createdAt?: number.timestamp
}

@meta.label 'Person name'
@expect.maxLength 20
export type PersonName = string.required

export interface Person extends Entity {
    @test.note 'own'
    name: PersonName
    @meta.label 'Manager'
    managerId?: Person.id
    home: {
        @meta.label 'Town'
        city: string
        street?: string
    }
}
