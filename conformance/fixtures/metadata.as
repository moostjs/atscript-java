import { Entity, Person, PersonName } from './base'

@test.note 'employee'
export interface Employee extends Person {
    @test.ref Person.name
    title?: PersonName
    @test.ref Department
    departmentId: Department.id
    department?: Department
    boss?: Employee
}

@meta.label 'Department'
export interface Department extends Entity {
    title: string
    @test.note 'members'
    members?: Employee[]
}

@meta.description 'Changed from another file'
annotate Person {
    @meta.label 'Full name'
    @test.note 'block'
    name
    @meta.label 'City'
    home.city
}

@meta.label 'Card'
export annotate Employee as EmployeeCard {
    @meta.label 'Card title'
    title
    @test.note 'copied'
    home.city
}

export interface Audited {
    @meta.label 'By'
    by: string
    at: {
        @expect.min 1
        day: number
    }
}

export interface Dated {
    at: {
        @expect.max 31
        day: number
        @meta.label 'Month'
        month?: number
    }
}

export type Both = Audited & Dated
export interface Uses { both: Both, again?: Both, city?: Person.home.city, home?: Person.home }
